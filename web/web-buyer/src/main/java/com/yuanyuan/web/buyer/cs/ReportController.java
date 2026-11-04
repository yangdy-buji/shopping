package com.yuanyuan.web.buyer.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.cs.api.ReportNoticeApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 举报与侵权通知（公开表单，迭代 5 切片 5D；客服 §3.3）：免登录（登录买家的违禁 / 仿冒举报记为本人工单）。按 IP 与邮箱（或账号）限频
 * （PublicRateLimiter.REPORT，#303 机制），人机验证启用时必须带通过的 Turnstile 令牌（#300 机制，未通过 RISK_CHALLENGE_REQUIRED）。
 * 版权 / 商标通知须带齐 §512(c)(3) 要素，缺项 COMMON_INVALID_ARGUMENT（details.field / details.missing）。
 */
@Tag(name = "buyer-cs")
@RestController
@RequestMapping("/api/buyer/v1/cs")
class ReportController {

    private final ReportNoticeApi reports;
    private final RiskApi risk;
    private final PublicRateLimiter limiter;

    ReportController(ReportNoticeApi reports, RiskApi risk, PublicRateLimiter limiter) {
        this.reports = reports;
        this.risk = risk;
        this.limiter = limiter;
    }

    /**
     * @param kind PROHIBITED_ITEM / COUNTERFEIT / COPYRIGHT / TRADEMARK / OTHER
     * @param offerIds 从商品页进入时带上（字符串 id）
     * @param infringingUrls 侵权材料所在页面的完整地址
     * @param goodFaithStatement 侵权通知：善意声明
     * @param accuracyStatement 侵权通知：准确且有权代表权利人的声明（under penalty of perjury）
     * @param signature 电子签名（全名）
     */
    record CaseReportRequest(
            String requestId,
            String kind,
            List<String> offerIds,
            List<String> infringingUrls,
            String description,
            String workDescription,
            String name,
            String email,
            String phone,
            String address,
            Boolean goodFaithStatement,
            Boolean accuracyStatement,
            String signature,
            String challengeToken) {

        @Override
        public String toString() {
            return "CaseReportRequest[requestId=" + requestId + ", kind=" + kind + "]";
        }
    }

    /** @param caseType REPORT / IP_NOTICE；created = false 表示同一 requestId 的重复提交 */
    record CaseReportResponse(String caseNo, String caseType, boolean created) {}

    @Operation(
            operationId = "submitCaseReport",
            summary = "举报违禁 / 仿冒商品或提交版权、商标侵权通知（免登录；按 IP 与邮箱限频，启用人机验证时须带令牌；幂等键 requestId 或 Idempotency-Key）")
    @PostMapping("/reports")
    CaseReportResponse report(
            @RequestBody CaseReportRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long buyerId = Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .map(SessionPrincipal::accountId)
                .orElse(0L);
        String ip = http.getRemoteAddr();
        String email = req.email() == null ? null : req.email().trim().toLowerCase(Locale.ROOT);
        limiter.check(
                PublicRateLimiter.REPORT,
                ip,
                email != null && !email.isBlank() ? email : buyerId > 0 ? "B" + buyerId : null);
        String provider = risk.challengeConfig().provider();
        if (provider != null
                && (req.challengeToken() == null || !risk.verifyChallenge(null, req.challengeToken(), ip))) {
            throw new BizException(
                    UserError.RISK_CHALLENGE_REQUIRED,
                    UserError.RISK_CHALLENGE_REQUIRED.defaultMessage(),
                    Map.of("challengeProvider", provider));
        }
        String requestId = req.requestId() != null && !req.requestId().isBlank() ? req.requestId() : idempotencyKey;
        ReportNoticeApi.ReportResult r = reports.submit(new ReportNoticeApi.SubmitReportCommand(
                requestId,
                buyerId,
                req.kind(),
                offerIds(req.offerIds()),
                req.infringingUrls(),
                req.description(),
                req.workDescription(),
                req.name(),
                req.email(),
                req.phone(),
                req.address(),
                Boolean.TRUE.equals(req.goodFaithStatement()),
                Boolean.TRUE.equals(req.accuracyStatement()),
                req.signature()));
        return new CaseReportResponse(r.caseNo(), r.caseType(), r.created());
    }

    private static List<Long> offerIds(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        try {
            return raw.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(s -> Long.valueOf(s.trim()))
                    .toList();
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.offerIdInvalid"),
                    Map.of("field", "offerIds"));
        }
    }
}
