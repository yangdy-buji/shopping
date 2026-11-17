package com.yuanyuan.web.buyer.site;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentApi.RecordConsentCommand;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentSource;
import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.PrivacyRequestApi;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.web.buyer.account.ClosureGuard;
import com.yuanyuan.web.buyer.analytics.AnonymousVisitor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 隐私：Cookie 同意回写与权利请求（隐私与合规（美国）“同意与偏好管理”“权利请求编排”；迭代 4 切片 4，设计变更 iteration-4 #81、#84）。
 * <ul>
 *   <li>同意以浏览器一方 Cookie 生效（同意前不加载统计脚本），这里只留证并更新 consent_state；登录买家同时写账号并合并访客状态；</li>
 *   <li>Sec-GPC: 1 视为退出出售 / 共享：广告与 SALE_SHARING 一律记 DENIED、来源 GPC，不论请求体（12 州要求识别 GPC）；</li>
 *   <li>游客可直接提交退出出售 / 共享（无需登录）；访问、删除、更正、导出须登录。</li>
 * </ul>
 */
@Tag(name = "buyer-privacy")
@RestController
@RequestMapping("/api/buyer/v1/privacy")
class PrivacyController {

    private final ConsentApi consents;
    private final PrivacyRequestApi requests;
    private final PublicRateLimiter limiter;
    private final ClosureGuard closure;
    private final PrivacyExportAssembler exports;
    private final Clock clock;

    PrivacyController(
            ConsentApi consents,
            PrivacyRequestApi requests,
            PublicRateLimiter limiter,
            ClosureGuard closure,
            PrivacyExportAssembler exports,
            Clock clock) {
        this.consents = consents;
        this.requests = requests;
        this.limiter = limiter;
        this.closure = closure;
        this.exports = exports;
        this.clock = clock;
    }

    /**
     * @param visitorId 同意 Cookie 中的访客 id（随机，不含个人信息）
     * @param textVersion 横幅 / 偏好中心文案版本
     */
    record ConsentRequest(
            String visitorId, Boolean analytics, Boolean advertising, String textVersion, String source) {}

    /** 实际生效的状态（GPC 时 advertising 恒为 false）。 */
    record ConsentResponse(boolean analytics, boolean advertising, boolean gpc) {}

    record PrivacyRequestBody(String requestId, String type, String visitorId, String jurisdiction) {}

    record PrivacyRequestResponse(String requestNo, String status, Instant dueAt) {}

    record PrivacyRequestItem(
            String requestNo,
            String type,
            String verificationStatus,
            String status,
            Instant receivedAt,
            Instant dueAt,
            Instant completedAt,
            boolean downloadable) {}

    @Operation(summary = "保存 Cookie 同意（分析 / 广告）；带 Sec-GPC: 1 时广告与出售共享记为拒绝（来源 GPC）")
    @PostMapping("/consents")
    ConsentResponse saveConsent(
            @RequestBody ConsentRequest req,
            @RequestHeader(value = "Sec-GPC", required = false) String secGpc,
            HttpServletRequest http) {
        boolean gpc = "1".equals(secGpc == null ? null : secGpc.trim());
        // analytics 为空：只回写 GPC 信号（同意层检测到 GPC 时每个会话一次），不代替买家做分析类决定
        Boolean analyticsChoice = req.analytics();
        boolean analytics = Boolean.TRUE.equals(analyticsChoice);
        boolean advertising = !gpc && Boolean.TRUE.equals(req.advertising());
        ConsentSource choiceSource = "FORM".equals(req.source()) ? ConsentSource.FORM : ConsentSource.BANNER;
        Optional<SessionPrincipal> buyer = Auth.current(http).filter(SessionPrincipal::isBuyer);
        String visitorId = req.visitorId();
        if (buyer.isEmpty() && visitorId == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        // 公开写接口按 IP + 访客 / 账号限频（变更 iteration-4 #303）
        limiter.check(PublicRateLimiter.CONSENT, http.getRemoteAddr(), subject(buyer, visitorId));
        if (visitorId != null) {
            write(ConsentApi.SUBJECT_VISITOR, visitorId, analyticsChoice, advertising, gpc, choiceSource, req, http);
        }
        // 归因用的匿名访客 id（yy_aid，HttpOnly，平台 SPI K1 待定 K1-2）另记一份，触点采集按它查退出状态
        String anonId = AnonymousVisitor.of(http);
        if (anonId != null && !anonId.equals(visitorId)) {
            write(ConsentApi.SUBJECT_VISITOR, anonId, analyticsChoice, advertising, gpc, choiceSource, req, http);
        }
        buyer.ifPresent(p -> {
            String uid = String.valueOf(p.accountId());
            write(ConsentApi.SUBJECT_USER, uid, analyticsChoice, advertising, gpc, choiceSource, req, http);
            if (visitorId != null) {
                consents.mergeVisitor(visitorId, p.accountId());
            }
        });
        return new ConsentResponse(analytics, advertising, gpc);
    }

    @Operation(summary = "提交隐私权利请求：游客只能退出出售 / 共享（OPT_OUT_SALE），访问 / 删除 / 更正 / 导出须登录；幂等键 requestId")
    @PostMapping("/requests")
    PrivacyRequestResponse submit(
            @RequestBody PrivacyRequestBody req,
            @RequestHeader(value = "Sec-GPC", required = false) String secGpc,
            HttpServletRequest http) {
        PrivacyRequestType type;
        try {
            type = PrivacyRequestType.valueOf(String.valueOf(req.type()));
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Optional<SessionPrincipal> buyer = Auth.current(http).filter(SessionPrincipal::isBuyer);
        Long userId = buyer.map(SessionPrincipal::accountId).orElse(null);
        limiter.check(PublicRateLimiter.PRIVACY_REQUEST, http.getRemoteAddr(), subject(buyer, req.visitorId()));
        if (type == PrivacyRequestType.DELETE && buyer.isPresent()) {
            // 删除即注销账号：与注销同一套前置判定（15 分钟内登录过、没有未完结订单与售后；变更 iteration-4 #317）
            closure.requireCloseable(buyer.get(), clock.instant());
        }
        PrivacyRequestApi.SubmitResult r = requests.submit(new PrivacyRequestApi.SubmitPrivacyRequestCommand(
                req.requestId(),
                type,
                userId,
                req.visitorId(),
                req.jurisdiction(),
                "1".equals(secGpc),
                http.getRemoteAddr(),
                http.getHeader("User-Agent")));
        return new PrivacyRequestResponse(r.requestNo(), r.status().name(), r.dueAt());
    }

    @Operation(summary = "我的隐私请求（最近 50 条）")
    @GetMapping("/requests")
    @BuyerOnly
    List<PrivacyRequestItem> mine(HttpServletRequest http) {
        return requests.listMine(Auth.buyer(http).accountId()).stream()
                .map(v -> new PrivacyRequestItem(
                        v.requestNo(),
                        v.type().name(),
                        v.verificationStatus(),
                        v.status().name(),
                        v.receivedAt(),
                        v.dueAt(),
                        v.completedAt(),
                        v.downloadable(clock.instant())))
                .toList();
    }

    @Operation(summary = "下载访问 / 导出请求的数据（JSON，完成后 30 天内；只能下载自己的请求）")
    @GetMapping("/requests/{requestNo}/export")
    @BuyerOnly
    ResponseEntity<PrivacyExportAssembler.PrivacyDataExport> export(
            @PathVariable String requestNo, HttpServletRequest http) {
        PrivacyExportAssembler.PrivacyDataExport body =
                exports.assemble(Auth.buyer(http).accountId(), requestNo);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"my-data-" + requestNo + ".json\"")
                .body(body);
    }

    private static String subject(Optional<SessionPrincipal> buyer, String visitorId) {
        return buyer.map(p -> "u:" + p.accountId()).orElse(visitorId == null ? null : "v:" + visitorId);
    }

    private void write(
            String subjectType,
            String subjectId,
            Boolean analytics,
            boolean advertising,
            boolean gpc,
            ConsentSource choiceSource,
            ConsentRequest req,
            HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        String ua = http.getHeader("User-Agent");
        String version = req.textVersion();
        if (analytics != null) {
            consents.record(new RecordConsentCommand(
                    null,
                    subjectType,
                    subjectId,
                    ConsentPurpose.ANALYTICS,
                    analytics ? ConsentStatus.GRANTED : ConsentStatus.DENIED,
                    choiceSource,
                    version,
                    ip,
                    ua));
        }
        ConsentStatus ads = advertising ? ConsentStatus.GRANTED : ConsentStatus.DENIED;
        ConsentSource adsSource = gpc ? ConsentSource.GPC : choiceSource;
        for (ConsentPurpose p : List.of(ConsentPurpose.ADVERTISING, ConsentPurpose.SALE_SHARING)) {
            consents.record(new RecordConsentCommand(null, subjectType, subjectId, p, ads, adsSource, version, ip, ua));
        }
    }
}
