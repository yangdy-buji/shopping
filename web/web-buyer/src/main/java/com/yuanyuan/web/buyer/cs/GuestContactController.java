package com.yuanyuan.web.buyer.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.GuestContactApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 游客联系表单（联系我们 / 无障碍反馈；一期收尾 A5，设计变更 iteration-4 #304）：免登录。按 IP 与邮箱限频（PublicRateLimiter.CONTACT），
 * 人机验证启用时必须带通过的 Turnstile 令牌（未通过 RISK_CHALLENGE_REQUIRED + challengeProvider）；建 GUEST 工单，只发不含正文的受理回执。
 */
@Tag(name = "buyer-cs")
@RestController
@RequestMapping("/api/buyer/v1/cs")
class GuestContactController {

    private final GuestContactApi contacts;
    private final RiskApi risk;
    private final PublicRateLimiter limiter;

    GuestContactController(GuestContactApi contacts, RiskApi risk, PublicRateLimiter limiter) {
        this.contacts = contacts;
        this.risk = risk;
        this.limiter = limiter;
    }

    /**
     * @param topic CONTACT（默认）/ ACCESSIBILITY / PRIVACY
     * @param challengeToken 人机验证令牌（站点设置 challengeProvider 不为空时必填）
     */
    record ContactRequest(
            String requestId,
            String email,
            String name,
            String topic,
            String orderNo,
            String subject,
            String content,
            String challengeToken) {

        @Override
        public String toString() {
            return "ContactRequest[requestId=" + requestId + ", topic=" + topic + "]";
        }
    }

    /** created = false 表示同一 requestId 的重复提交。 */
    record ContactResponse(String caseNo, boolean created) {}

    @Operation(summary = "游客联系表单：建客服工单并发送不含正文的受理回执；按 IP 与邮箱限频，启用人机验证时须带令牌；幂等键 requestId 或 Idempotency-Key")
    @PostMapping("/contact")
    ContactResponse contact(
            @RequestBody ContactRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        String email = req.email() == null ? null : req.email().trim().toLowerCase(Locale.ROOT);
        limiter.check(PublicRateLimiter.CONTACT, ip, email);
        String provider = risk.challengeConfig().provider();
        if (provider != null
                && (req.challengeToken() == null || !risk.verifyChallenge(null, req.challengeToken(), ip))) {
            throw new BizException(
                    UserError.RISK_CHALLENGE_REQUIRED,
                    UserError.RISK_CHALLENGE_REQUIRED.defaultMessage(),
                    Map.of("challengeProvider", provider));
        }
        String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : idempotencyKey;
        GuestContactApi.GuestContactResult r = contacts.submit(new GuestContactApi.GuestContactCommand(
                requestId, req.email(), req.name(), req.topic(), req.orderNo(), req.subject(), req.content()));
        return new ContactResponse(r.caseNo(), r.created());
    }
}
