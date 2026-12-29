package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.PickupDeskApi;
import com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand;
import com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver;
import com.yuanyuan.fulfillment.api.PickupDeskApi.PickupLabel;
import com.yuanyuan.fulfillment.api.PickupDeskApi.PickupLookup;
import com.yuanyuan.fulfillment.api.PickupDeskApi.PickupQuery;
import com.yuanyuan.fulfillment.api.PickupDeskApi.PickupRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“门店自提”（变更 cn-#144，设计 24 页 §5.4、§5.5）：备货、打标签、核对取货码后交货、补记交货、延长、到期确认退款。权限 fulfillment:pickup；
 * 每个写操作记审计（只含单号、件数与原因，不含取货人信息和取货码）。
 */
@Tag(name = "admin-pickup-desk")
@RestController
@RequestMapping("/api/admin/v1/fulfillment/pickups")
class PickupDeskAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final PickupDeskApi desk;
    private final MerchantApi merchants;
    private final AuditApi audit;
    private final AftersaleAdminApi aftersales;
    private final VoucherLookupRateLimiter lookupLimiter;
    private final String buyerBaseUrl;

    PickupDeskAdminController(
            PickupDeskApi desk,
            MerchantApi merchants,
            AuditApi audit,
            AftersaleAdminApi aftersales,
            VoucherLookupRateLimiter lookupLimiter,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.desk = desk;
        this.merchants = merchants;
        this.audit = audit;
        this.aftersales = aftersales;
        this.lookupLimiter = lookupLimiter;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    record PickupDeskStore(String id, String name) {}

    record PickupDeskItem(String itemId, String title, String quantity) {}

    /** block 为空表示现在可以交货；toConfirm 为待处理：逾期未取要催领，或申请取消等店员确认包裹还在；overdue 为已过最晚取货时间（仍可交货）；cancelRequestedAt 有值即为申请取消。 */
    record PickupDeskOrder(
            String deliveryNo,
            String orderNo,
            String storeId,
            String storeName,
            String pickupNo,
            String status,
            int packageCount,
            List<PickupDeskItem> items,
            String payAmount,
            String currency,
            String contactName,
            String phoneMasked,
            Instant expectedReadyAt,
            Instant readyAt,
            Instant holdUntil,
            boolean toConfirm,
            String refundReason,
            String block,
            Instant handedOverAt,
            String handedMethod,
            String handedBy,
            String handedNote,
            Instant cancelRequestedAt,
            boolean overdue,
            String dueAmount) {
        static PickupDeskOrder of(PickupRow r) {
            return new PickupDeskOrder(
                    r.deliveryNo(),
                    r.orderNo(),
                    String.valueOf(r.storeId()),
                    r.storeName(),
                    r.pickupNo(),
                    r.status().name(),
                    r.packageCount(),
                    r.items().stream()
                            .map(i -> new PickupDeskItem(
                                    String.valueOf(i.itemId()),
                                    i.title(),
                                    i.quantity().toString()))
                            .toList(),
                    r.payAmount().amount().toPlainString(),
                    r.payAmount().currency().getCurrencyCode(),
                    r.contactName(),
                    r.phoneMasked(),
                    r.expectedReadyAt(),
                    r.readyAt(),
                    r.holdUntil(),
                    r.toConfirm(),
                    r.refundReason(),
                    r.block(),
                    r.handedOverAt(),
                    r.handedMethod(),
                    r.handedBy() == null ? null : String.valueOf(r.handedBy()),
                    r.handedNote(),
                    r.cancelRequestedAt(),
                    r.overdue(),
                    r.due() == null ? null : r.due().amount().toPlainString());
        }
    }

    /**
     * @param scanUrl 标签二维码内容（买家自助扫码打开的页面），只在备好与补打时返回一次
     * @param selfService 买家可以扫标签自助取件：标签上印“用微信扫一扫”
     */
    record PickupDeskLabel(
            String deliveryNo,
            String pickupNo,
            int packageCount,
            Instant holdUntil,
            String scanUrl,
            boolean selfService) {
        @Override
        public String toString() {
            return "PickupDeskLabel[deliveryNo=" + deliveryNo + "]";
        }
    }

    record PickupReadyRequest(Integer packageCount, String dueAmount) {}

    record PickupUnavailableRequest(List<String> unsellableItemIds, String reason) {}

    record PickupLookupRequest(String storeId, String token, String code, String phoneLast4) {
        @Override
        public String toString() {
            return "PickupLookupRequest[storeId=" + storeId + "]";
        }
    }

    record PickupHandOverRequest(String storeId, String note, Boolean dueCollected) {}

    record PickupDifferenceRequest(String itemId, String amount) {}

    record PickupRecordRequest(String reason) {}

    record PickupExtendRequest(Integer days) {}

    record PickupExtended(Instant holdUntil) {}

    @Operation(summary = "自提门店（开通过自提的，含已停用，供筛选与交货时选择）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @GetMapping("/stores")
    List<PickupDeskStore> stores() {
        return merchants.listStores(SELLER, false).stream()
                .filter(s -> s.pickup() != null && s.pickup().warehouseId() != null)
                .map(s -> new PickupDeskStore(String.valueOf(s.id()), s.name()))
                .toList();
    }

    @Operation(summary = "自提单列表：tab = PREPARING / READY / TO_CONFIRM / DONE / ALL；keyword 为订单号或取货号")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @GetMapping
    PageResult<PickupDeskOrder> list(
            @RequestParam(required = false) String storeId,
            @RequestParam(defaultValue = "ALL") String tab,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return desk.list(new PickupQuery(
                        SELLER,
                        storeId == null || storeId.isBlank() ? null : id(storeId, "storeId"),
                        tab,
                        keyword,
                        new PageQuery(page, size)))
                .map(PickupDeskOrder::of);
    }

    @Operation(summary = "已备好：生成取货号与包裹标签，通知买家来取")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/ready")
    PickupDeskLabel ready(
            @PathVariable String deliveryNo, @RequestBody PickupReadyRequest req, HttpServletRequest http) {
        int count = req.packageCount() == null ? 1 : req.packageCount();
        PickupDeskLabel l = label(desk.markReady(command(deliveryNo, http), count, money(req.dueAmount())));
        record(
                http,
                "fulfillment:pickup:ready",
                deliveryNo,
                Map.of("packageCount", count, "due", req.dueAmount() == null ? "" : req.dueAmount()));
        return l;
    }

    private static com.yuanyuan.common.Money money(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return com.yuanyuan.common.Money.of(v.trim(), com.yuanyuan.common.site.SiteContext.currency());
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    @Operation(summary = "补打标签：旧标签随即失效")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/label")
    PickupDeskLabel reissue(@PathVariable String deliveryNo, HttpServletRequest http) {
        PickupDeskLabel l = label(desk.reissueLabel(command(deliveryNo, http)));
        record(http, "fulfillment:pickup:relabel", deliveryNo, Map.of());
        return l;
    }

    @Operation(summary = "无法备货：整单退款；unsellableItemIds 为缺少或损坏、不回可售库存的行")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/unavailable")
    void unavailable(
            @PathVariable String deliveryNo, @RequestBody PickupUnavailableRequest req, HttpServletRequest http) {
        List<Long> bad = req.unsellableItemIds() == null
                ? List.of()
                : req.unsellableItemIds().stream()
                        .map(v -> id(v, "unsellableItemIds"))
                        .toList();
        desk.cannotPrepare(command(deliveryNo, http), bad, req.reason());
        record(http, "fulfillment:pickup:unavailable", deliveryNo, Map.of("reason", req.reason(), "unsellable", bad));
    }

    @Operation(summary = "查取货码：动态码，或 8 位取货码 + 取货人手机后 4 位（每名员工每分钟限次，与核销台共用）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/lookup")
    PickupDeskOrder lookup(@RequestBody PickupLookupRequest req, HttpServletRequest http) {
        lookupLimiter.check(Auth.admin(http).accountId());
        return PickupDeskOrder.of(desk.lookup(
                new PickupLookup(SELLER, id(req.storeId(), "storeId"), req.token(), req.code(), req.phoneLast4())));
    }

    @Operation(summary = "交货（重复点击只记一次）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/hand-over")
    void handOver(@PathVariable String deliveryNo, @RequestBody PickupHandOverRequest req, HttpServletRequest http) {
        long store = id(req.storeId(), "storeId");
        desk.handOver(new HandOver(
                SELLER,
                deliveryNo,
                store,
                "STAFF_CODE",
                Auth.admin(http).accountId(),
                req.note(),
                Boolean.TRUE.equals(req.dueCollected())));
        record(
                http,
                "fulfillment:pickup:hand-over",
                deliveryNo,
                Map.of("storeId", store, "dueCollected", Boolean.TRUE.equals(req.dueCollected())));
    }

    @Operation(summary = "补记交货：货已被取走但没有扫码；过期后也可以，原因必填")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/record")
    void recordHandedOver(
            @PathVariable String deliveryNo, @RequestBody PickupRecordRequest req, HttpServletRequest http) {
        desk.recordHandedOver(command(deliveryNo, http), req.reason());
        record(http, "fulfillment:pickup:record", deliveryNo, Map.of("reason", req.reason()));
    }

    @Operation(summary = "逾期未取结案：过了最晚取货时间仍没来取，不退款，货不回可售库存；原因必填")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/close-uncollected")
    void closeUncollected(
            @PathVariable String deliveryNo, @RequestBody PickupRecordRequest req, HttpServletRequest http) {
        desk.closeUncollected(command(deliveryNo, http), req.reason());
        record(http, "fulfillment:pickup:close-uncollected", deliveryNo, Map.of("reason", req.reason()));
    }

    @Operation(summary = "延长保留期（营业日）")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/extend")
    PickupExtended extend(
            @PathVariable String deliveryNo, @RequestBody PickupExtendRequest req, HttpServletRequest http) {
        int days = req.days() == null ? 0 : req.days();
        Instant until = desk.extend(command(deliveryNo, http), days);
        record(http, "fulfillment:pickup:extend", deliveryNo, Map.of("days", days));
        return new PickupExtended(until);
    }

    @Operation(summary = "买家申请了取消：确认包裹还在货架上，退款")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/confirm-expired")
    void confirmExpired(@PathVariable String deliveryNo, HttpServletRequest http) {
        desk.confirmOnShelf(command(deliveryNo, http));
        record(http, "fulfillment:pickup:confirm-expired", deliveryNo, Map.of());
    }

    @Operation(summary = "退差价：实际偏轻时按金额退一部分，只用于已交货的自提订单；同一订单累计有上限，不回库存")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/orders/{orderNo}/refund-difference")
    void refundDifference(
            @PathVariable String orderNo,
            @RequestBody PickupDifferenceRequest req,
            @RequestHeader("Idempotency-Key") String key,
            HttpServletRequest http) {
        com.yuanyuan.common.Money amount = money(req.amount());
        aftersales.refundPickupDifference(new AftersaleAdminApi.PickupDifferenceCommand(
                key, SELLER, Auth.admin(http).accountId(), orderNo, id(req.itemId(), "itemId"), amount));
        record(
                http,
                "fulfillment:pickup:refund-difference",
                orderNo,
                Map.of("itemId", req.itemId(), "amount", amount == null ? "" : amount.toPlainString()));
    }

    record PickupContactView(String name, String phone) {}

    @Operation(summary = "查看取货人完整手机号，供店员电话催领；只限备货中和待取货的单，每次查看记审计")
    @RequirePermission(Permissions.FULFILLMENT_PICKUP)
    @PostMapping("/{deliveryNo}/contact/reveal")
    PickupContactView revealContact(@PathVariable String deliveryNo, HttpServletRequest http) {
        PickupDeskApi.PickupContact c = desk.contact(SELLER, deliveryNo);
        record(http, "fulfillment:pickup:contact", deliveryNo, Map.of()); // 先记审计再返回，记不上就不给明文
        return new PickupContactView(c.name(), c.phone());
    }

    private static DeskCommand command(String deliveryNo, HttpServletRequest http) {
        return new DeskCommand(SELLER, deliveryNo, Auth.admin(http).accountId());
    }

    private PickupDeskLabel label(PickupLabel l) {
        return new PickupDeskLabel(
                l.deliveryNo(),
                l.pickupNo(),
                l.packageCount(),
                l.holdUntil(),
                buyerBaseUrl.replaceAll("/+$", "") + "/pickup/" + l.token(),
                l.selfService());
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
                "PICKUP",
                target,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
