package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatSessionView;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 提交询盘（设计 22-B2B 贸易站 §5.2）。 */
@Tag(name = "b2b-inquiries")
@RestController
@RequestMapping("/api/b2b/v1")
@B2bFeature(B2bConfigController.INQUIRY_FLAG)
class B2bInquiryController {

    static final B2bRateLimiter.Scene INQUIRY = new B2bRateLimiter.Scene(
            "inquiry",
            Duration.ofMinutes(10),
            "web.rate.b2b-inquiry.per-ip",
            20,
            "web.rate.b2b-inquiry.per-subject",
            20);
    /** 同一邮箱（已登录按联系人）每个 UTC 日的硬上限：超过即拒（确认信发到这个邮箱，防止拿别人的邮箱刷信）。 */
    static final B2bRateLimiter.Scene INQUIRY_EMAIL = new B2bRateLimiter.Scene(
            "inquiry-email",
            Duration.ofHours(24),
            "web.rate.b2b-inquiry-email.per-ip",
            200,
            "b2b.limit.inquiry-email-daily",
            20);

    /**
     * 幂等的调用方是固定值：Key 本身是全局唯一的请求号（领域也按它去重），换网络、登录之后重试要先拿到首次结果，而不是再过一次人机验证。
     */
    private static final String CALLER = "b2b-inquiry";

    private static final String ENDPOINT = "POST /api/b2b/v1/inquiries";
    static final String HONEYPOT_METRIC = "shop.b2b.honeypot";

    private static final Logger log = LoggerFactory.getLogger(B2bInquiryController.class);

    private final InquiryApi inquiries;
    private final B2bGuardApi guard;
    private final B2bIdempotency idempotency;
    private final B2bRateLimiter limiter;
    private final B2bVisitor visitor;
    private final FeatureFlags flags;
    private final ChatBuyerApi chat;
    private final B2bChatCaller chatCaller;
    private final Counter honeypot;

    B2bInquiryController(
            InquiryApi inquiries,
            B2bGuardApi guard,
            B2bIdempotency idempotency,
            B2bRateLimiter limiter,
            B2bVisitor visitor,
            FeatureFlags flags,
            ChatBuyerApi chat,
            B2bChatCaller chatCaller,
            MeterRegistry meters) {
        this.inquiries = inquiries;
        this.guard = guard;
        this.idempotency = idempotency;
        this.limiter = limiter;
        this.visitor = visitor;
        this.flags = flags;
        this.chat = chat;
        this.chatCaller = chatCaller;
        this.honeypot = meters.counter(HONEYPOT_METRIC);
    }

    /** 长度与格式由领域校验（COMMON_INVALID_ARGUMENT，details.field），这里的上限只进接口文档。 */
    record SubmitInquiryRequest(
            @Schema(implementation = InquiryType.class) String type,
            @Schema(maxLength = 160) String company,
            @Schema(maxLength = 80) String contactName,
            @Schema(maxLength = 254) String email,
            @Schema(nullable = true, maxLength = 40) String phone,
            @Schema(maxLength = 120) String market,
            @Schema(nullable = true, maxLength = 300) String productNote,
            @Schema(nullable = true, maxLength = 200) String quantityNote,
            @Schema(maxLength = 4000) String message,

            @Schema(nullable = true, description = "At most 30 published listing slugs")
            List<String> listingSlugs,

            @Schema(nullable = true, description = "At most 5")
            List<String> uploadTokens,

            @Schema(allowableValues = {"en", "zh"}) String language,
            @Schema(nullable = true, maxLength = 500) String sourcePage,
            InquiryUtm utm,
            String consentVersion,
            @Schema(description = "Must be true") Boolean consent,
            @Schema(nullable = true) String turnstileToken,

            @Schema(nullable = true, description = "Leave empty")
            String website) {

        @Override
        public String toString() {
            return "SubmitInquiryRequest[type=" + type + "]";
        }
    }

    record InquiryUtm(
            @Schema(nullable = true, maxLength = 120) String source,
            @Schema(nullable = true, maxLength = 120) String medium,
            @Schema(nullable = true, maxLength = 120) String campaign,
            @Schema(nullable = true, maxLength = 120) String term,
            @Schema(nullable = true, maxLength = 120) String content) {

        Map<String, String> toMap() {
            Map<String, String> m = new TreeMap<>();
            put(m, "source", source);
            put(m, "medium", medium);
            put(m, "campaign", campaign);
            put(m, "term", term);
            put(m, "content", content);
            return m;
        }

        private static void put(Map<String, String> m, String k, String v) {
            if (v != null) {
                m.put(k, v);
            }
        }
    }

    record SubmittedInquiry(String inquiryNo, boolean accountEnabled) {}

    @Operation(summary = "提交询盘（Idempotency-Key 必填；同一 Key 重放返回首次的询盘号）")
    @PostMapping("/inquiries")
    @ResponseStatus(HttpStatus.CREATED)
    SubmittedInquiry submit(
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody SubmitInquiryRequest req,
            HttpServletRequest http,
            HttpServletResponse res) {
        B2bIdempotency.requireValid(key);
        String ip = EdgeClient.ip(http);
        Long contactId = visitor.contactId(http);
        if (req.website() != null && !req.website().isBlank()) {
            // 机器人：回成功的形状，不落库、不发信；限频照常，看不出差别
            limit(ip, contactId);
            honeypot.increment();
            log.warn("b2b inquiry dropped: honeypot filled");
            return submitted(inquiries.decoyInquiryNo());
        }
        return idempotency.run(CALLER, ENDPOINT, key, fingerprint(req), SubmittedInquiry.class, () -> {
            limit(ip, contactId);
            SubmitInquiryCommand cmd = command(key, req, contactId, chatSession(http, res), ip);
            // 入口的记录不在了（过期、Redis 不可用）也先按请求号认出重试，再谈人机验证
            InquiryReceipt done = inquiries.findReplay(cmd).orElse(null);
            if (done != null) {
                return submitted(done.inquiryNo());
            }
            guard.requireHuman(req.turnstileToken(), ip);
            // 已经验证过真人，CHALLENGE 到这里等于通过，只有黑名单（BLOCK）会拒绝；人机验证没启用时 CHALLENGE 由它按 429 拒绝
            String email = B2bArguments.emailSubject(req.email());
            guard.assess(RiskScene.B2B_INQUIRY, email, ip);
            limiter.check(INQUIRY_EMAIL, null, contactId == null ? email : B2bArguments.contactSubject(contactId));
            return submitted(inquiries.submit(cmd).inquiryNo());
        });
    }

    /** 这位访客 / 联系人名下最近的、说过话的会话（归属按凭证认定）；聊天没开或出错不影响询盘。 */
    private Long chatSession(HttpServletRequest http, HttpServletResponse res) {
        if (!flags.isOn(B2bConfigController.CHAT_FLAG)) {
            return null;
        }
        try {
            return chat.current(chatCaller.of(http, res))
                    .filter(s -> s.lastSeq() > 0)
                    .map(ChatSessionView::id)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn(
                    "b2b inquiry not linked to a chat session: cause={}",
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** 已登录按联系人计（同一办公室出口不互相挤占，换网络也绕不开），匿名按 IP。 */
    private void limit(String ip, Long contactId) {
        if (contactId == null) {
            limiter.check(INQUIRY, ip, null);
        } else {
            limiter.check(INQUIRY, null, B2bArguments.contactSubject(contactId));
        }
    }

    private static SubmitInquiryCommand command(
            String key, SubmitInquiryRequest req, Long contactId, Long chatSessionId, String ip) {
        if (!Boolean.TRUE.equals(req.consent())) {
            throw B2bArguments.invalid("consent");
        }
        return new SubmitInquiryCommand(
                key,
                InquirySource.FORM,
                type(req.type()),
                req.company(),
                req.contactName(),
                req.email(),
                req.phone(),
                req.market(),
                req.quantityNote(),
                req.message(),
                req.productNote(),
                req.listingSlugs(),
                req.uploadTokens(),
                req.language(),
                req.sourcePage(),
                req.utm() == null ? Map.of() : req.utm().toMap(),
                req.consentVersion(),
                contactId,
                chatSessionId,
                ip);
    }

    private SubmittedInquiry submitted(String inquiryNo) {
        return new SubmittedInquiry(inquiryNo, flags.isOn(B2bConfigController.ACCOUNT_FLAG));
    }

    /** 与领域的提交指纹同一组字段：不含 turnstileToken、website（每次都不同）与来源页、UTM（刷新页面后会变，不改变询盘内容）。 */
    private static Object fingerprint(SubmitInquiryRequest r) {
        return Arrays.asList(
                r.type(),
                r.company(),
                r.contactName(),
                r.email(),
                r.phone(),
                r.market(),
                r.productNote(),
                r.quantityNote(),
                r.message(),
                r.listingSlugs(),
                r.uploadTokens());
    }

    private static InquiryType type(String raw) {
        return Arrays.stream(InquiryType.values())
                .filter(t -> t.name().equals(raw))
                .findFirst()
                .orElseThrow(() -> B2bArguments.invalid("type"));
    }
}
