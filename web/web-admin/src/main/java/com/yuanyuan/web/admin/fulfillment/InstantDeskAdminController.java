package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.InstantDeskApi;
import com.yuanyuan.fulfillment.api.InstantDeskApi.DeskCommand;
import com.yuanyuan.fulfillment.api.InstantDeskApi.InstantQuery;
import com.yuanyuan.fulfillment.api.InstantDeskApi.InstantRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“即时配送”（变更 cn-#170，设计 24 页 §6.3）：备好、重叫骑手、核实没叫到、整单退款、门店自己送到。权限与门店自提相同（同一批店员）；每个写操作与查看电话都记审计，
 * 审计不含收货人与骑手的信息。
 */
@Tag(name = "admin-instant-desk")
@RestController
@RequestMapping("/api/admin/v1/fulfillment/instant")
class InstantDeskAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final InstantDeskApi desk;
    private final MerchantApi merchants;
    private final AuditApi audit;

    InstantDeskAdminController(InstantDeskApi desk, MerchantApi merchants, AuditApi audit) {
        this.desk = desk;
        this.merchants = merchants;
        this.audit = audit;
    }

    record InstantDeskStore(String id, String name) {}

    record InstantDeskItem(String itemId, String title, String quantity) {}

    /**
     * @param attention 要店员处理的原因（InstantDeskApi.Attention），没有为空
     * @param attentionReason 服务商的原因码，没有为空
     * @param cost 实际运费与违约金合计
     * @param cancelling 买家取消在等骑手撤回结果
     * @param refunding 门店已要求整单退款
     */
    record InstantDeskOrder(
            String deliveryNo,
            String orderNo,
            String storeId,
            String storeName,
            String status,
            String riderStatus,
            String courier,
            String attention,
            String attentionReason,
            Integer distanceMeters,
            int packageCount,
            List<InstantDeskItem> items,
            String contactName,
            String phoneMasked,
            Instant expectedReadyAt,
            Instant readyAt,
            Instant riderCalledAt,
            String cost,
            String currency,
            boolean cancelling,
            boolean refunding,
            Instant createdAt) {
        static InstantDeskOrder of(InstantRow r) {
            return new InstantDeskOrder(
                    r.deliveryNo(),
                    r.orderNo(),
                    String.valueOf(r.storeId()),
                    r.storeName(),
                    r.status().name(),
                    r.riderStatus() == null ? null : r.riderStatus().name(),
                    r.courier(),
                    r.attention() == null ? null : r.attention().name(),
                    r.attentionReason(),
                    r.distanceMeters(),
                    r.packageCount(),
                    r.items().stream()
                            .map(i -> new InstantDeskItem(
                                    String.valueOf(i.itemId()),
                                    i.title(),
                                    i.quantity().toString()))
                            .toList(),
                    r.contactName(),
                    r.phoneMasked(),
                    r.expectedReadyAt(),
                    r.readyAt(),
                    r.riderCalledAt(),
                    r.cost().amount().toPlainString(),
                    r.cost().currency().getCurrencyCode(),
                    r.cancelling(),
                    r.refunding(),
                    r.createdAt());
        }

        @Override
        public String toString() {
            return "InstantDeskOrder[deliveryNo=" + deliveryNo + "]";
        }
    }

    record InstantReadyRequest(Integer packageCount) {}

    record InstantReasonRequest(String reason) {}

    record InstantUndeliverableRequest(List<String> unsellableItemIds, String reason) {}

    record InstantContactView(String name, String phone, String address) {
        @Override
        public String toString() {
            return "InstantContactView[***]";
        }
    }

    /** found 为 false 表示现在没有骑手或配送公司没给信息。 */
    record InstantRiderView(boolean found, String name, String phone) {
        @Override
        public String toString() {
            return "InstantRiderView[found=" + found + "]";
        }
    }

    @Operation(summary = "开通过即时配送的门店（含已停用，供筛选）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @GetMapping("/stores")
    List<InstantDeskStore> instantStores() {
        return merchants.listStores(SELLER, false).stream()
                .filter(s -> s.instant() != null && !s.instant().tiers().isEmpty())
                .map(s -> new InstantDeskStore(String.valueOf(s.id()), s.name()))
                .toList();
    }

    @Operation(summary = "即时配送单列表：tab = PREPARING / WAITING / DELIVERING / ATTENTION / DONE / ALL；keyword 为订单号")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @GetMapping
    PageResult<InstantDeskOrder> instantOrders(
            @RequestParam(required = false) String storeId,
            @RequestParam(defaultValue = "ALL") String tab,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return desk.list(new InstantQuery(
                        SELLER,
                        storeId == null || storeId.isBlank() ? null : id(storeId, "storeId"),
                        tab,
                        keyword,
                        new PageQuery(page, size)))
                .map(InstantDeskOrder::of);
    }

    @Operation(summary = "已备好：随即叫骑手（会产生配送费）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/ready")
    void instantReady(@PathVariable String deliveryNo, @RequestBody InstantReadyRequest req, HttpServletRequest http) {
        int count = req.packageCount() == null ? 1 : req.packageCount();
        desk.markReady(command(deliveryNo, http), count);
        record(http, "fulfillment:instant:ready", deliveryNo, Map.of("packageCount", count));
    }

    @Operation(summary = "重叫骑手：还在等的骑手先撤回，撤回成功后自动再叫（可能有违约金）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/redial")
    void instantRedial(@PathVariable String deliveryNo, HttpServletRequest http) {
        desk.redial(command(deliveryNo, http));
        record(http, "fulfillment:instant:redial", deliveryNo, Map.of());
    }

    @Operation(summary = "不叫骑手了（门店自己送）：停止再叫，已叫到的撤回（可能有违约金）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/stop-rider")
    void instantStopRider(@PathVariable String deliveryNo, HttpServletRequest http) {
        desk.stopRider(command(deliveryNo, http));
        record(http, "fulfillment:instant:stop-rider", deliveryNo, Map.of());
    }

    @Operation(summary = "已向配送公司核实没有骑手：之后可以重叫或退款；原因必填")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/confirm-no-rider")
    void instantConfirmNoRider(
            @PathVariable String deliveryNo, @RequestBody InstantReasonRequest req, HttpServletRequest http) {
        desk.confirmNoRider(command(deliveryNo, http), req.reason());
        record(http, "fulfillment:instant:confirm-no-rider", deliveryNo, Map.of("reason", req.reason()));
    }

    @Operation(summary = "送不了：整单退款，已叫的骑手先撤回；unsellableItemIds 为缺少或损坏、不回可售库存的行")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/undeliverable")
    void instantUndeliverable(
            @PathVariable String deliveryNo, @RequestBody InstantUndeliverableRequest req, HttpServletRequest http) {
        List<Long> bad = req.unsellableItemIds() == null
                ? List.of()
                : req.unsellableItemIds().stream()
                        .map(v -> id(v, "unsellableItemIds"))
                        .toList();
        desk.cannotDeliver(command(deliveryNo, http), bad, req.reason());
        record(
                http,
                "fulfillment:instant:undeliverable",
                deliveryNo,
                Map.of("reason", req.reason(), "unsellable", bad));
    }

    @Operation(summary = "记已送到：门店自己送到，或骑手已送到但系统没收到结果；原因必填")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/record-delivered")
    void instantRecordDelivered(
            @PathVariable String deliveryNo, @RequestBody InstantReasonRequest req, HttpServletRequest http) {
        desk.recordDelivered(command(deliveryNo, http), req.reason());
        record(http, "fulfillment:instant:record-delivered", deliveryNo, Map.of("reason", req.reason()));
    }

    @Operation(summary = "查看收货人电话与地址，门店自己送或联系买家时用；只限没结束的单，每次查看记审计")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/contact/reveal")
    InstantContactView instantContact(@PathVariable String deliveryNo, HttpServletRequest http) {
        InstantDeskApi.InstantContact c = desk.contact(SELLER, deliveryNo);
        record(http, "fulfillment:instant:contact", deliveryNo, Map.of()); // 先记审计再返回，记不上就不给明文
        return new InstantContactView(c.name(), c.phone(), c.address());
    }

    @Operation(summary = "查看骑手姓名与电话：向配送公司现查，不保存；每次查看记审计")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/rider/reveal")
    InstantRiderView instantRider(@PathVariable String deliveryNo, HttpServletRequest http) {
        InstantDeskApi.RiderView r = desk.rider(SELLER, deliveryNo);
        record(http, "fulfillment:instant:rider", deliveryNo, Map.of());
        return r == null ? new InstantRiderView(false, null, null) : new InstantRiderView(true, r.name(), r.phone());
    }

    private static DeskCommand command(String deliveryNo, HttpServletRequest http) {
        return new DeskCommand(SELLER, deliveryNo, Auth.admin(http).accountId());
    }

    private static long id(String v, String field) {
        try {
            return Long.parseLong(v == null ? "" : v.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fieldInvalid", field));
        }
    }

    private void record(HttpServletRequest http, String action, String target, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                Auth.admin(http).accountId(),
                SELLER,
                action,
                "INSTANT_DELIVERY",
                target,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
