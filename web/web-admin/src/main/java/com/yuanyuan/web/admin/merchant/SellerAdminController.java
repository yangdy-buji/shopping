package com.yuanyuan.web.admin.merchant;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffView;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.ApplicationView;
import com.yuanyuan.merchant.api.SellerOnboardingApi.ProfileReview;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerDetail;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerPayout;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerProfile;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerSummary;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.merchant.api.SellerStatus;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import com.yuanyuan.product.api.CatalogAdminApi.OfferListItemView;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 商家管理：邀请、资质审核、暂停与恢复（变更 iteration-5 #1065）。 */
@Tag(name = "merchant-sellers")
@RestController
@RequestMapping("/api/admin/v1/merchant/sellers")
@RequirePermission({Permissions.MERCHANT_MANAGE, Permissions.MERCHANT_REVIEW})
class SellerAdminController {

    private static final Logger log = LoggerFactory.getLogger(SellerAdminController.class);

    private static final Duration DOCUMENT_TTL = Duration.ofMinutes(10);

    private final SellerOnboardingApi onboarding;
    private final OfferSellerApi offers;
    private final NotificationSendApi mails;
    private final ObjectProvider<ObjectStorage> storage;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final String sellerUrl;

    SellerAdminController(
            SellerOnboardingApi onboarding,
            OfferSellerApi offers,
            NotificationSendApi mails,
            ObjectProvider<ObjectStorage> storage,
            AuditApi audit,
            TransactionTemplate tx,
            @Value("${shop.seller.base-url:http://localhost:8003}") String sellerUrl) {
        this.onboarding = onboarding;
        this.offers = offers;
        this.mails = mails;
        this.storage = storage;
        this.audit = audit;
        this.tx = tx;
        this.sellerUrl = sellerUrl;
    }

    /** @param status ONBOARDING / ACTIVE / SUSPENDED / CLOSED；@param pendingApplicationId 有资料待审核时非空 */
    record SellerJson(
            String sellerId,
            String name,
            String legalName,
            CooperationMode cooperationMode,
            String status,
            String pendingApplicationId,
            Instant createdAt) {}

    record SellerApplicationAdminJson(
            String applicationId,
            String kind,
            String status,
            SellerProfile profile,
            Instant submittedAt,
            Instant reviewedAt,
            String reviewedBy,
            String reviewNote) {}

    record SellerStaffAdminJson(
            String staffId,
            String email,
            String name,
            SellerRole role,
            String status,
            Instant lastLoginAt,
            Instant createdAt) {
        @Override
        public String toString() {
            return "SellerStaffAdminJson[staffId=" + staffId + "]";
        }
    }

    record SellerDetailJson(
            SellerJson seller,
            List<SellerApplicationAdminJson> applications,
            List<SellerStaffAdminJson> staff,
            @Schema(nullable = true) ProfileReview review) {}

    record InviteSellerRequest(
            String sellerName, CooperationMode cooperationMode, String ownerEmail, String ownerName) {
        @Override
        public String toString() {
            return "InviteSellerRequest[cooperationMode=" + cooperationMode + "]";
        }
    }

    record ReviewSellerRequest(boolean approved, String note) {}

    record ChangeSellerStatusRequest(String status, String reason) {}

    record SellerDocumentUrl(String url) {}

    @Operation(operationId = "merchantSellers", summary = "第三方商家列表；有资料待审核的排在前面")
    @GetMapping
    PageResult<SellerJson> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean pendingOnly,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return onboarding
                .sellers(new SellerOnboardingApi.SellerFilter(status, keyword, pendingOnly), new PageQuery(page, size))
                .map(SellerAdminController::json);
    }

    @Operation(operationId = "merchantSeller", summary = "商家详情：资料提交记录与员工；收款账号只有后四位")
    @GetMapping("/{sellerId}")
    SellerDetailJson detail(@PathVariable String sellerId) {
        return view(onboarding.seller(id(sellerId)));
    }

    @Operation(operationId = "merchantSellerInvite", summary = "邀请商家：建商家与店长账号并发邀请邮件")
    @PostMapping
    @RequirePermission(Permissions.MERCHANT_MANAGE)
    SellerDetailJson invite(@RequestBody InviteSellerRequest req, HttpServletRequest http) {
        return view(tx.execute(st -> {
            SellerDetail d =
                    onboarding.invite(req.sellerName(), req.cooperationMode(), req.ownerEmail(), req.ownerName());
            record(
                    http,
                    "merchant:seller:invite",
                    d.seller().sellerId(),
                    Map.of("cooperationMode", d.seller().cooperationMode().name()),
                    null);
            sendInvite(d, "seller-invite:" + d.staff().getFirst().staffId());
            return d;
        }));
    }

    @Operation(operationId = "merchantSellerResendInvite", summary = "给还没登录过的店长重发邀请邮件")
    @PostMapping("/{sellerId}/resend-invite")
    @RequirePermission(Permissions.MERCHANT_MANAGE)
    SellerDetailJson resendInvite(@PathVariable String sellerId, HttpServletRequest http) {
        return view(tx.execute(st -> {
            SellerDetail d = onboarding.seller(id(sellerId));
            record(http, "merchant:seller:resend-invite", d.seller().sellerId(), Map.of(), null);
            sendInvite(d, "seller-invite:" + UUID.randomUUID());
            return d;
        }));
    }

    @Operation(operationId = "merchantSellerReview", summary = "审核资料；首次通过即开店，退回必须写原因（商家可见）")
    @PostMapping("/applications/{applicationId}/review")
    @RequirePermission(Permissions.MERCHANT_REVIEW)
    SellerDetailJson review(
            @PathVariable String applicationId, @RequestBody ReviewSellerRequest req, HttpServletRequest http) {
        return view(tx.execute(st -> {
            ApplicationView a = onboarding.review(id(applicationId), req.approved(), req.note(), operator(http));
            SellerDetail d = onboarding.seller(a.sellerId());
            record(
                    http,
                    "merchant:application:review",
                    a.sellerId(),
                    Map.of("applicationId", applicationId, "kind", a.kind(), "status", a.status()),
                    a.reviewNote());
            sendResult(d, a);
            return d;
        }));
    }

    @Operation(operationId = "merchantSellerStatus", summary = "暂停（同时下架全部商品）、恢复商家，或取消还没通过审核的邀请")
    @PostMapping("/{sellerId}/status")
    @RequirePermission(Permissions.MERCHANT_MANAGE)
    SellerDetailJson changeStatus(
            @PathVariable String sellerId, @RequestBody ChangeSellerStatusRequest req, HttpServletRequest http) {
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "report.reasonRequired"));
        }
        return view(tx.execute(st -> {
            SellerDetail d = onboarding.changeStatus(id(sellerId), req.status());
            if (SellerStatus.SUSPENDED.equals(d.seller().status())) {
                offShelfAll(d.seller().sellerId());
            }
            record(
                    http,
                    "merchant:seller:status",
                    d.seller().sellerId(),
                    Map.of("status", d.seller().status()),
                    reason);
            return d;
        }));
    }

    /** 暂停后买家不能再下单：在售商品全部下架；恢复后由商家自己核对库存再上架。 */
    private void offShelfAll(long sellerId) {
        List<Long> before = List.of();
        while (true) {
            List<Long> ids = offers
                    .listOffers(
                            sellerId,
                            new OfferQuery(OfferStatus.ON_SHELF, null, null, null, null, sellerId),
                            new PageQuery(1, PageQuery.MAX_SIZE))
                    .items()
                    .stream()
                    .map(OfferListItemView::offerId)
                    .toList();
            if (ids.isEmpty()) {
                return;
            }
            if (ids.equals(before)) {
                // 有商品下不了架：整个暂停回滚，不留“已暂停但还能买”的状态
                throw new BizException(CommonError.COMMON_CONFLICT);
            }
            offers.offShelf(sellerId, ids, "seller suspended");
            before = ids;
        }
    }

    @Operation(operationId = "merchantApplicationPayout", summary = "审核时查看完整收款账号（记审计）")
    @PostMapping("/applications/{applicationId}/payout")
    @RequirePermission(Permissions.MERCHANT_REVIEW)
    SellerPayout applicationPayout(@PathVariable String applicationId, HttpServletRequest http) {
        return tx.execute(st -> {
            SellerPayout p = onboarding.applicationPayout(id(applicationId));
            record(http, "merchant:payout:reveal", null, Map.of("applicationId", applicationId), null);
            return p;
        });
    }

    @Operation(operationId = "merchantSellerPayout", summary = "线下打款时查看商家当前的完整收款账号（记审计）")
    @PostMapping("/{sellerId}/payout")
    @RequirePermission({Permissions.MERCHANT_REVIEW, Permissions.SETTLEMENT_SELLER})
    SellerPayout sellerPayout(@PathVariable String sellerId, HttpServletRequest http) {
        return tx.execute(st -> {
            long seller = id(sellerId);
            SellerPayout p =
                    onboarding.approvedPayout(seller).orElseThrow(() -> new BizException(CommonError.COMMON_NOT_FOUND));
            record(http, "merchant:payout:reveal", seller, Map.of(), null);
            return p;
        });
    }

    @Operation(operationId = "merchantApplicationDocument", summary = "查看资质材料（10 分钟有效）")
    @GetMapping("/{sellerId}/document")
    @RequirePermission(Permissions.MERCHANT_REVIEW)
    SellerDocumentUrl document(@PathVariable String sellerId, @RequestParam String key) {
        // 只签发该商家提交过的材料
        boolean known = onboarding.seller(id(sellerId)).applications().stream()
                .flatMap(a -> a.profile().documents().stream())
                .anyMatch(d -> d.key().equals(key));
        ObjectStorage s = storage.getIfAvailable();
        if (!known || s == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return new SellerDocumentUrl(s.presignGet(key, DOCUMENT_TTL).url());
    }

    /** 只发给还没登录过的店长；在事务里调用，提交后才发。 */
    private void sendInvite(SellerDetail d, String requestId) {
        d.staff().stream()
                .filter(s -> s.role() == SellerRole.OWNER && "INVITED".equals(s.status()))
                .findFirst()
                .ifPresent(s -> send(
                        requestId,
                        "SELLER_INVITE",
                        s,
                        Map.of("sellerName", d.seller().name(), "loginUrl", sellerUrl)));
    }

    private void sendResult(SellerDetail d, ApplicationView a) {
        boolean zh = SiteContext.chinaSite();
        boolean ok = "APPROVED".equals(a.status());
        String result = zh ? ok ? "审核通过" : "资料需要修改" : ok ? "Approved" : "Changes requested";
        d.staff().stream()
                .filter(s -> s.role() == SellerRole.OWNER && "ACTIVE".equals(s.status()))
                .forEach(s -> send(
                        "seller-review:" + a.applicationId() + ":" + s.staffId(),
                        "SELLER_APPLICATION_RESULT",
                        s,
                        Map.of(
                                "sellerName",
                                d.seller().name(),
                                "resultText",
                                result,
                                "note",
                                a.reviewNote() == null ? "" : a.reviewNote(),
                                "loginUrl",
                                sellerUrl)));
    }

    /** 提交后在后台发：发信服务应答可能要十几秒，不让运营等着；临时故障由发送服务按退避重发，仍没收到可点重发邀请。 */
    private void send(String requestId, String template, StaffView to, Map<String, String> vars) {
        SendNowCommand cmd =
                new SendNowCommand(requestId, template, "EMAIL", "SELLER_STAFF", to.staffId(), to.email(), vars);
        // 指定语言：员工 id 不是买家 id，不能拿去查语言偏好
        SendOptions options = new SendOptions(null, SiteContext.chinaSite() ? "zh-CN" : "en-US", null);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                Thread.ofVirtual().name("seller-mail-" + to.staffId()).start(() -> {
                    try {
                        mails.sendNow(cmd, options);
                    } catch (RuntimeException e) {
                        // 异常消息可能带邮箱地址，只记类名
                        log.warn(
                                "seller mail not sent: template={}, staffId={}, cause={}",
                                template,
                                to.staffId(),
                                e.getClass().getSimpleName());
                    }
                });
            }
        });
    }

    private void record(
            HttpServletRequest http, String action, Long sellerId, Map<String, Object> detail, String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                SessionPrincipal.ADMIN,
                operator(http),
                sellerId,
                action,
                "SELLER",
                sellerId == null ? String.valueOf(detail.get("applicationId")) : String.valueOf(sellerId),
                detail,
                reason != null && reason.length() > 255 ? reason.substring(0, 255) : reason,
                http.getRemoteAddr()));
    }

    private static long operator(HttpServletRequest http) {
        return Auth.admin(http).accountId();
    }

    private static long id(String v) {
        try {
            return Long.parseLong(v == null ? "" : v.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static SellerJson json(SellerSummary s) {
        return new SellerJson(
                String.valueOf(s.sellerId()),
                s.name(),
                s.legalName(),
                s.cooperationMode(),
                s.status(),
                s.pendingApplicationId() == null ? null : String.valueOf(s.pendingApplicationId()),
                s.createdAt());
    }

    private SellerDetailJson view(SellerDetail d) {
        return new SellerDetailJson(
                json(d.seller()),
                d.applications().stream()
                        .map(a -> new SellerApplicationAdminJson(
                                String.valueOf(a.applicationId()),
                                a.kind(),
                                a.status(),
                                a.profile(),
                                a.submittedAt(),
                                a.reviewedAt(),
                                a.reviewedBy() == null ? null : String.valueOf(a.reviewedBy()),
                                a.reviewNote()))
                        .toList(),
                d.staff().stream()
                        .map(s -> new SellerStaffAdminJson(
                                String.valueOf(s.staffId()),
                                s.email(),
                                s.name(),
                                s.role(),
                                s.status(),
                                s.lastLoginAt(),
                                s.createdAt()))
                        .toList(),
                onboarding.profileReview(d.seller().sellerId()).orElse(null));
    }
}
