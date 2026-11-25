package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatBuyerApi.MessagePage;
import com.yuanyuan.chat.api.ChatBuyerApi.OpenCommand;
import com.yuanyuan.chat.api.ChatBuyerApi.Opened;
import com.yuanyuan.chat.api.ChatBuyerApi.SendCommand;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSessionView;
import com.yuanyuan.chat.api.ChatStreamListener;
import com.yuanyuan.chat.api.ChatStreamSubscription;
import com.yuanyuan.chat.api.ChatSystemCode;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.web.b2b.B2bRateLimiter.Scene;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * 站点聊天（设计 22-B2B 贸易站 §6.3、§8）。开关 {@code chat.enabled} 关着一律 404。匿名可用：归属只看访客 Cookie 与登录会话，
 * 别人的会话与不存在的会话同样 404。
 */
@Tag(name = "b2b-chat")
@RestController
@RequestMapping("/api/b2b/v1/chat/sessions")
@B2bFeature(B2bConfigController.CHAT_FLAG)
class B2bChatController {

    /** 建会话：同一 IP 10 分钟 20 次。 */
    static final Scene OPEN = new Scene(
            "chat-open", Duration.ofMinutes(10), "web.rate.b2b-chat-open-ip", 20, "web.rate.b2b-chat-open", 20);

    /** 发消息：同一 IP 每分钟 60 条，同一会话每分钟 20 条。 */
    static final Scene SEND = new Scene(
            "chat-send", Duration.ofMinutes(1), "web.rate.b2b-chat-send-ip", 60, "web.rate.b2b-chat-send", 20);

    /** 转人工、关闭。 */
    static final Scene ACT =
            new Scene("chat-act", Duration.ofMinutes(1), "web.rate.b2b-chat-act-ip", 30, "web.rate.b2b-chat-act", 10);

    /** 建立下行连接：断线重连与多标签页够用，防止反复建连。 */
    static final Scene STREAM = new Scene(
            "chat-stream", Duration.ofMinutes(1), "web.rate.b2b-chat-stream-ip", 120, "web.rate.b2b-chat-stream", 60);

    /** 轮询与读会话：宽松，每会话 / 每访客每分钟 60 次。 */
    static final Scene READ = new Scene(
            "chat-read", Duration.ofMinutes(1), "web.rate.b2b-chat-read-ip", 600, "web.rate.b2b-chat-read", 60);

    /** 比服务端单连接时长（10 分钟）略长，正常情况下由服务端先结束。 */
    private static final long EMITTER_TIMEOUT_MS = Duration.ofMinutes(11).toMillis();

    /** 幂等的调用方是固定值，同提交询盘：换网络、登录之后重试先拿到首次结果。 */
    private static final String CONTACT_CALLER = "b2b-chat-contact";

    private static final String CONTACT_ENDPOINT = "POST /api/b2b/v1/chat/sessions/{id}/contact";

    private static final Logger log = LoggerFactory.getLogger(B2bChatController.class);

    private static final Duration WARN_EVERY = Duration.ofMinutes(10);

    private final AtomicLong sourceWarnedAt = new AtomicLong();
    private final ChatBuyerApi chat;
    private final InquiryApi inquiries;
    private final ContactApi contacts;
    private final B2bGuardApi guard;
    private final B2bIdempotency idempotency;
    private final FeatureFlags flags;
    private final B2bRateLimiter limiter;
    private final B2bChatCaller callers;
    private final B2bVisitorCookie cookies;
    private final JsonMapper json;

    B2bChatController(
            ChatBuyerApi chat,
            InquiryApi inquiries,
            ContactApi contacts,
            B2bGuardApi guard,
            B2bIdempotency idempotency,
            FeatureFlags flags,
            B2bRateLimiter limiter,
            B2bChatCaller callers,
            B2bVisitorCookie cookies,
            JsonMapper json) {
        this.chat = chat;
        this.inquiries = inquiries;
        this.contacts = contacts;
        this.guard = guard;
        this.idempotency = idempotency;
        this.flags = flags;
        this.limiter = limiter;
        this.callers = callers;
        this.cookies = cookies;
        this.json = json;
    }

    // ---------------------------------------------------------------- 形状（web/web-b2b/api-contract.md）

    /** @param listSlugs 选品清单，最多 30 个 */
    record B2bChatOpenRequest(
            String language,
            String page,
            @Schema(nullable = true) String listingSlug,
            List<String> listSlugs,
            @Schema(nullable = true) String turnstileToken) {

        @Override
        public String toString() {
            return "B2bChatOpenRequest[language=" + language + "]";
        }
    }

    record B2bChatContext(
            String page, @Schema(nullable = true) String listingSlug) {}

    record B2bChatSendRequest(String clientMessageId, String text, B2bChatContext context) {

        @Override
        public String toString() {
            return "B2bChatSendRequest[clientMessageId=" + clientMessageId + "]";
        }
    }

    record B2bChatSession(
            String id,
            ChatSessionStatus status,
            String language,
            boolean aiPending,
            @Schema(nullable = true) String agentName,
            boolean contactSubmitted,
            boolean showContactCard,
            int lastSeq,
            @Schema(nullable = true) Instant reopenUntil) {

        static B2bChatSession of(ChatSessionView v) {
            return new B2bChatSession(
                    Long.toString(v.id()),
                    v.status(),
                    v.language(),
                    v.aiPending(),
                    v.agentName(),
                    v.contactSubmitted(),
                    v.showContactCard(),
                    v.lastSeq(),
                    v.reopenUntil());
        }
    }

    record B2bChatCitation(String refNo, String slug, Map<String, String> title) {}

    record B2bChatMessage(
            int seq,
            ChatSender sender,
            @Schema(nullable = true) ChatSystemCode systemCode,
            String text,
            String language,
            Map<String, String> translations,
            @Schema(nullable = true) String originalText,
            List<B2bChatCitation> citations,
            Instant createdAt,
            @Schema(nullable = true) String clientMessageId) {

        static B2bChatMessage of(ChatMessageView m) {
            return new B2bChatMessage(
                    m.seq(),
                    m.sender(),
                    m.systemCode(),
                    m.text(),
                    m.language(),
                    m.translations(),
                    m.originalText(),
                    m.citations().stream()
                            .map(c -> new B2bChatCitation(c.refNo(), c.slug(), c.title()))
                            .toList(),
                    m.createdAt(),
                    // 只有自己的消息需要它去重；坐席的客户端消息号不给买家
                    m.sender() == ChatSender.BUYER ? m.clientMessageId() : null);
        }
    }

    /** 联系方式卡片；不进消息流，不给模型。 */
    record B2bChatContactRequest(
            @Schema(maxLength = 160) String company,
            @Schema(maxLength = 80) String contactName,
            @Schema(maxLength = 254) String email,
            @Schema(maxLength = 120) String market,
            @Schema(description = "Must be true") Boolean consent,
            String consentVersion,
            @Schema(nullable = true) String turnstileToken) {

        @Override
        public String toString() {
            return "B2bChatContactRequest[]";
        }
    }

    record B2bChatContactReceipt(String inquiryNo) {}

    record B2bChatMessagePage(List<B2bChatMessage> items, B2bChatSession session) {}

    // ---------------------------------------------------------------- 会话

    @Operation(summary = "建会话（201）；已有未关闭的会话直接返回那一条（200，不再做人机验证）")
    @ApiResponse(responseCode = "201")
    @ApiResponse(responseCode = "200")
    @PostMapping
    ResponseEntity<B2bChatSession> open(
            @RequestBody B2bChatOpenRequest req, HttpServletRequest http, HttpServletResponse res) {
        ChatCaller caller = enter(OPEN, http, res);
        Optional<ChatSessionView> existing = chat.openSession(caller);
        Opened opened;
        if (existing.isPresent()) {
            opened = new Opened(existing.get(), false, null);
        } else {
            guard.requireHuman(req.turnstileToken(), EdgeClient.ip(http));
            opened = chat.open(caller, new OpenCommand(req.language(), req.page(), req.listingSlug(), req.listSlugs()));
        }
        String token = opened.newVisitorToken();
        if (token == null && opened.created()) {
            // 沿用原凭证：有效期已顺延 90 天，Cookie 跟着续
            token = caller.visitorToken();
        }
        if (token != null) {
            res.addHeader(HttpHeaders.SET_COOKIE, cookies.of(token).toString());
        }
        return ResponseEntity.status(opened.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(B2bChatSession.of(opened.session()));
    }

    @Operation(summary = "当前会话；没有未关闭的、也没有仍可继续的会话时 204")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "204", content = @Content)
    @GetMapping("/current")
    ResponseEntity<B2bChatSession> current(HttpServletRequest http, HttpServletResponse res) {
        ChatCaller caller = enter(READ, http, res);
        limiter.check(READ, null, caller.contactId() != null ? "c:" + caller.contactId() : caller.visitorToken());
        return chat.current(caller)
                .map(v ->
                        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(B2bChatSession.of(v)))
                .orElseGet(() -> ResponseEntity.noContent()
                        .cacheControl(CacheControl.noStore())
                        .build());
    }

    // ---------------------------------------------------------------- 消息

    @Operation(summary = "发消息；同一 clientMessageId 重放回同一条")
    @ApiResponse(responseCode = "201")
    @PostMapping("/{id}/messages")
    ResponseEntity<B2bChatMessage> send(
            @PathVariable String id,
            @RequestBody B2bChatSendRequest req,
            HttpServletRequest http,
            HttpServletResponse res) {
        ChatCaller caller = enter(SEND, http, res);
        long sessionId = own(SEND, caller, id);
        B2bChatContext ctx = req.context();
        ChatMessageView m = chat.send(
                caller,
                sessionId,
                new SendCommand(
                        req.clientMessageId(),
                        req.text(),
                        ctx == null ? null : ctx.page(),
                        ctx == null ? null : ctx.listingSlug(),
                        aiSource(http)));
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(B2bChatMessage.of(m));
    }

    @Operation(summary = "序号大于 after 的消息（升序，最多 100 条）与会话；SSE 不可用时轮询用")
    @GetMapping("/{id}/messages")
    ResponseEntity<B2bChatMessagePage> messages(
            @PathVariable String id,
            @RequestParam(defaultValue = "0") int after,
            @RequestParam(defaultValue = "100") int limit,
            HttpServletRequest http,
            HttpServletResponse res) {
        ChatCaller caller = enter(READ, http, res);
        MessagePage page = chat.messages(caller, own(READ, caller, id), after, limit);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new B2bChatMessagePage(
                        page.items().stream().map(B2bChatMessage::of).toList(), B2bChatSession.of(page.session())));
    }

    @Operation(summary = "下行 SSE：event message（id 为 seq）、session、ping；10 分钟正常结束，客户端带 after 或 Last-Event-ID 重连")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE, schema = @Schema(type = "string")))
    @GetMapping(path = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> events(
            @PathVariable String id,
            @RequestParam(defaultValue = "0") int after,
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
            HttpServletRequest http,
            HttpServletResponse res) {
        ChatCaller caller = enter(STREAM, http, res);
        long sessionId = own(STREAM, caller, id);
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        AtomicReference<ChatStreamSubscription> subscription = new AtomicReference<>();
        Runnable release = () -> Optional.ofNullable(subscription.get()).ifPresent(ChatStreamSubscription::close);
        emitter.onCompletion(release);
        emitter.onError(e -> release.run());
        emitter.onTimeout(() -> {
            release.run();
            emitter.complete();
        });
        subscription.set(chat.stream(
                caller,
                sessionId,
                Math.max(after, seq(lastEventId)),
                EdgeClient.ip(http),
                new SseListener(emitter, json, caller.contactId(), B2bSessions.epoch(http))));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                // 反向代理不要攒着不发
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }

    // ---------------------------------------------------------------- 转人工、关闭

    @Operation(summary = "要求人工")
    @PostMapping("/{id}/handoff")
    ResponseEntity<B2bChatSession> handoff(@PathVariable String id, HttpServletRequest http, HttpServletResponse res) {
        ChatCaller caller = enter(ACT, http, res);
        long sessionId = own(ACT, caller, id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(B2bChatSession.of(chat.handoff(caller, sessionId)));
    }

    @Operation(summary = "提交联系方式（Idempotency-Key 必填；同一 Key 重放返回首次的询盘号）：生成来源为聊天的询盘并挂到会话")
    @PostMapping("/{id}/contact")
    @ResponseStatus(HttpStatus.CREATED)
    B2bChatContactReceipt contact(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody B2bChatContactRequest req,
            HttpServletRequest http,
            HttpServletResponse res) {
        if (!flags.isOn(B2bConfigController.INQUIRY_FLAG)) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        B2bIdempotency.requireValid(key);
        ChatCaller caller = enter(ACT, http, res);
        long sessionId = own(ACT, caller, id);
        String ip = EdgeClient.ip(http);
        return idempotency.run(
                CONTACT_CALLER,
                CONTACT_ENDPOINT,
                key,
                // 同 POST /inquiries：不含人机令牌与同意版本
                Arrays.asList(sessionId, req.company(), req.contactName(), req.email(), req.market()),
                B2bChatContactReceipt.class,
                () -> {
                    SubmitInquiryCommand cmd = contactCommand(key, req, caller, sessionId, ip);
                    InquiryReceipt replay = inquiries.findReplay(cmd).orElse(null);
                    if (replay != null) {
                        // 重放只补没挂上的：其间可能又提交过、挂了新的商机
                        attach(() -> chat.attachOpportunityIfAbsent(sessionId, replay.opportunityNo()), sessionId);
                        return new B2bChatContactReceipt(replay.inquiryNo());
                    }
                    limitContact(caller.contactId(), ip);
                    guard.requireHuman(req.turnstileToken(), ip);
                    String email = B2bArguments.emailSubject(req.email());
                    guard.assess(RiskScene.B2B_INQUIRY, email, ip);
                    limiter.check(
                            B2bInquiryController.INQUIRY_EMAIL,
                            null,
                            caller.contactId() == null ? email : B2bArguments.contactSubject(caller.contactId()));
                    InquiryReceipt done = inquiries.submit(cmd);
                    attach(() -> chat.attachOpportunity(sessionId, done.opportunityNo()), sessionId);
                    return new B2bChatContactReceipt(done.inquiryNo());
                });
    }

    /** 询盘已落库；这一步没成由 InquirySubmitted 事件补挂，不让买家重交。 */
    private static void attach(Runnable link, long sessionId) {
        try {
            link.run();
        } catch (RuntimeException e) {
            log.warn(
                    "chat session not linked to its opportunity yet, the event will: session={} cause={}",
                    sessionId,
                    e.getClass().getSimpleName());
        }
    }

    private void limitContact(Long contactId, String ip) {
        if (contactId == null) {
            limiter.check(B2bInquiryController.INQUIRY, ip, null);
        } else {
            limiter.check(B2bInquiryController.INQUIRY, null, B2bArguments.contactSubject(contactId));
        }
    }

    private SubmitInquiryCommand contactCommand(
            String key, B2bChatContactRequest req, ChatCaller caller, long sessionId, String ip) {
        if (!Boolean.TRUE.equals(req.consent())) {
            throw B2bArguments.invalid("consent");
        }
        ChatSessionView session = chat.session(caller, sessionId);
        return new SubmitInquiryCommand(
                key,
                InquirySource.CHAT,
                InquiryType.WHOLESALE,
                req.company(),
                req.contactName(),
                req.email(),
                null,
                req.market(),
                null,
                null,
                null,
                chat.interest(caller, sessionId),
                List.of(),
                session.language(),
                null,
                Map.of(),
                req.consentVersion(),
                caller.contactId(),
                sessionId,
                ip);
    }

    @Operation(summary = "关闭会话；7 天内再发消息即继续")
    @ApiResponse(responseCode = "204", content = @Content)
    @PostMapping("/{id}/close")
    ResponseEntity<Void> close(@PathVariable String id, HttpServletRequest http, HttpServletResponse res) {
        ChatCaller caller = enter(ACT, http, res);
        long sessionId = own(ACT, caller, id);
        chat.close(caller, sessionId);
        return ResponseEntity.noContent().build();
    }

    // ----------------------------------------------------------------

    /** AI 轮数按来源计的 IP；取不到可信的不计（只剩会话与访客上限），站点转发头出问题时要看得到。 */
    private String aiSource(HttpServletRequest http) {
        Optional<String> ip = EdgeClient.trustedIp(http);
        if (ip.isEmpty()) {
            long now = System.nanoTime();
            long last = sourceWarnedAt.get();
            if ((last == 0 || now - last >= WARN_EVERY.toNanos()) && sourceWarnedAt.compareAndSet(last, now)) {
                log.warn(
                        "CHAT_AI_SOURCE_UNKNOWN: no trusted {} header, AI turns are not limited by address",
                        EdgeClient.HEADER);
            }
        }
        return ip.orElse(null);
    }

    /** 按 IP 限频 → 认人（登录后首次带来的访客凭证在这里绑定并换发）。开关由 {@link B2bAccess} 判。 */
    private ChatCaller enter(Scene scene, HttpServletRequest http, HttpServletResponse res) {
        limiter.check(scene, EdgeClient.ip(http), null);
        return callers.of(http, res);
    }

    /** 先核归属再计会话桶：别人拿会话号刷不掉本人的额度；按解析后的号计，前导零等写法算同一个。 */
    private long own(Scene scene, ChatCaller caller, String id) {
        long sessionId = sessionId(id);
        chat.session(caller, sessionId);
        limiter.check(scene, null, Long.toString(sessionId));
        return sessionId;
    }

    private static long sessionId(String id) {
        if (id.length() > 19 || !id.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new BizException(ChatError.CHAT_NOT_FOUND);
        }
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(ChatError.CHAT_NOT_FOUND);
        }
    }

    /** EventSource 自动重连带的序号；不是数字按没有。 */
    private static int seq(String lastEventId) {
        if (lastEventId == null || !lastEventId.matches("\\d{1,9}")) {
            return 0;
        }
        return Integer.parseInt(lastEventId);
    }

    /** 写到 SSE；同一个虚拟线程按序调用。 */
    private final class SseListener implements ChatStreamListener<ChatSessionView> {

        private final SseEmitter emitter;
        private final JsonMapper json;
        private final Long contactId;
        private final int sessionEpoch;

        SseListener(SseEmitter emitter, JsonMapper json, Long contactId, int sessionEpoch) {
            this.emitter = emitter;
            this.json = json;
            this.contactId = contactId;
            this.sessionEpoch = sessionEpoch;
        }

        /** 已登录的：账户开关关了、会话不再有效（匿名化、更正邮箱）就结束，由客户端重连后按未登录处理。 */
        @Override
        public boolean allowed() {
            return flags.isOn(B2bConfigController.CHAT_FLAG)
                    && (contactId == null
                            || (flags.isOn(B2bConfigController.ACCOUNT_FLAG)
                                    && contacts.sessionValid(contactId, sessionEpoch)));
        }

        @Override
        public void onMessage(ChatMessageView message) throws IOException {
            emitter.send(SseEmitter.event()
                    .id(Integer.toString(message.seq()))
                    .name("message")
                    .data(json.writeValueAsString(B2bChatMessage.of(message)), MediaType.TEXT_PLAIN));
        }

        @Override
        public void onSession(ChatSessionView session) throws IOException {
            emitter.send(SseEmitter.event()
                    .name("session")
                    .data(json.writeValueAsString(B2bChatSession.of(session)), MediaType.TEXT_PLAIN));
        }

        @Override
        public void onPing() throws IOException {
            emitter.send(SseEmitter.event().name("ping").data("{}", MediaType.TEXT_PLAIN));
        }

        @Override
        public void onEnd() {
            emitter.complete();
        }
    }
}
