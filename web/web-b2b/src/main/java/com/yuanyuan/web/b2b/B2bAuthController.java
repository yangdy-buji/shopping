package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.b2b.api.ContactAuthApi;
import com.yuanyuan.b2b.api.ContactAuthApi.ContactSession;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 邮件链接登录（设计 22-B2B 贸易站 §5.1）。链接只在 POST 时消费，邮件扫描器预取不会用掉它。 */
@Tag(name = "b2b-auth")
@RestController
@RequestMapping("/api/b2b/v1/auth")
@B2bFeature(B2bConfigController.ACCOUNT_FLAG)
class B2bAuthController {

    static final Duration IDLE = Duration.ofDays(30);
    static final Duration ABSOLUTE = Duration.ofDays(90);

    static final B2bRateLimiter.Scene LINK = new B2bRateLimiter.Scene(
            "auth-link", Duration.ofMinutes(10), "web.rate.b2b-link.per-ip", 10, "web.rate.b2b-link.per-subject", 10);
    /** 同一邮箱每个 UTC 日的硬上限；登记与否都一样计数。 */
    static final B2bRateLimiter.Scene LINK_EMAIL = new B2bRateLimiter.Scene(
            "auth-link-email",
            Duration.ofHours(24),
            "web.rate.b2b-link-email.per-ip",
            200,
            "b2b.limit.login-link-email-daily",
            20);

    static final B2bRateLimiter.Scene CONSUME = new B2bRateLimiter.Scene(
            "auth-consume",
            Duration.ofMinutes(10),
            "web.rate.b2b-consume.per-ip",
            20,
            "web.rate.b2b-consume.per-subject",
            20);

    private static final Logger log = LoggerFactory.getLogger(B2bAuthController.class);

    private final ContactAuthApi auth;
    private final B2bGuardApi guard;
    private final B2bRateLimiter limiter;
    private final B2bVisitorCookie cookies;
    private final Clock clock;

    B2bAuthController(
            ContactAuthApi auth, B2bGuardApi guard, B2bRateLimiter limiter, B2bVisitorCookie cookies, Clock clock) {
        this.auth = auth;
        this.guard = guard;
        this.limiter = limiter;
        this.cookies = cookies;
        this.clock = clock;
    }

    record LoginLinkRequest(
            @Schema(maxLength = 254) String email,
            @Schema(allowableValues = {"en", "zh"}) String language,
            @Schema(nullable = true) String turnstileToken) {

        @Override
        public String toString() {
            return "LoginLinkRequest[language=" + language + "]";
        }
    }

    record LoginLinkResponse(int cooldownSeconds) {}

    record ConsumeLinkRequest(String token) {

        @Override
        public String toString() {
            return "ConsumeLinkRequest[]";
        }
    }

    record SignedInResponse(String displayName) {

        @Override
        public String toString() {
            return "SignedInResponse[]";
        }
    }

    @Operation(summary = "发一次性登录链接（邮箱是否登记，返回都一样）")
    @PostMapping("/link")
    @ResponseStatus(HttpStatus.ACCEPTED)
    LoginLinkResponse link(@RequestBody LoginLinkRequest req, HttpServletRequest http) {
        String ip = EdgeClient.ip(http);
        limiter.check(LINK, ip, null);
        guard.requireHuman(req.turnstileToken(), ip);
        // 人机验证之后才按邮箱计数：否则不花成本就能占满别人邮箱的次数
        limiter.check(LINK_EMAIL, null, B2bArguments.emailSubject(req.email()));
        return new LoginLinkResponse(auth.requestLink(req.email(), req.language(), ip));
    }

    @Operation(summary = "用邮件链接里的令牌登录，建立新会话")
    @PostMapping("/consume")
    SignedInResponse consume(@RequestBody ConsumeLinkRequest req, HttpServletRequest http) {
        limiter.check(CONSUME, EdgeClient.ip(http), null);
        ContactSession s = auth.consume(req.token());
        // 旧会话（可能是另一位联系人，或被人预先种下）连同属性一起作废，再建新的；令牌无效时不动现有会话
        SessionLogin.logout(http);
        SessionLogin.rotate(http, IDLE);
        Instant now = clock.instant();
        SessionLogin.bind(
                http,
                new SessionPrincipal(
                        SessionPrincipal.B2B_CONTACT,
                        s.contactId(),
                        null,
                        null,
                        Set.of(),
                        now,
                        now.plus(ABSOLUTE),
                        // 采购商没有设备登录记录
                        0));
        B2bSessions.bindEpoch(http, s.sessionEpoch());
        log.info("b2b contact signed in: contactId={}", s.contactId());
        return new SignedInResponse(s.displayName());
    }

    @Operation(summary = "退出登录（没有会话也返回 204）")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest http, HttpServletResponse res) {
        SessionLogin.logout(http);
        // 共用电脑：聊天的访客凭证一起清掉
        res.addHeader(HttpHeaders.SET_COOKIE, cookies.clear().toString());
    }
}
