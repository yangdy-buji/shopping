package com.yuanyuan.web.admin.trade;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.csv.Csv;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.ExportLimits;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台订单页的内部备注与 CSV 导出（管理后台 #10；phase1-closeout A13，iteration-4 #336）。
 *
 * <ul>
 *   <li>备注：{@code GET/POST /orders/{orderNo}/remarks}，读 trade:order:read、写 trade:order:operate；审计在交易内与写入同一事务
 *   <li>导出：{@code GET /orders.csv}，筛选同订单列表，trade:order:read；同步生成，行数上限取运行参数 admin.export.max-rows（缺省 10000，{@link ExportLimits}；超出提示缩小范围）；
 *       买家标识掩码、收货地只有州与邮编前 3 位；防公式注入；记审计 trade:order:export（筛选条件、行数、摘要），响应 no-store 与 X-Content-SHA256
 * </ul>
 */
@Tag(name = "admin-trade")
@RestController
@RequestMapping("/api/admin/v1")
class OrderRemarkExportController {

    private final OpsOrderApi ops;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final ExportLimits limits;

    OrderRemarkExportController(OpsOrderApi ops, AuditApi audit, TransactionTemplate tx, ExportLimits limits) {
        this.limits = limits;
        this.ops = ops;
        this.audit = audit;
        this.tx = tx;
    }

    record OrderRemarkItem(String id, String operatorId, String content, Instant createdAt) {}

    record OrderRemarkRequest(String content) {}

    @Operation(summary = "订单内部备注（仅商家与平台可见）")
    @GetMapping("/orders/{orderNo}/remarks")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    List<OrderRemarkItem> remarks(@PathVariable String orderNo) {
        return ops.remarks(orderNo).stream()
                .map(OrderRemarkExportController::item)
                .toList();
    }

    @Operation(summary = "追加订单内部备注（1–1000 字符，只追加不修改；审计 trade.order.remark）")
    @PostMapping("/orders/{orderNo}/remarks")
    @RequirePermission(Permissions.TRADE_ORDER_OPERATE)
    OrderRemarkItem addRemark(
            @PathVariable String orderNo, @RequestBody OrderRemarkRequest req, HttpServletRequest http) {
        return item(ops.addRemark(Auth.admin(http).accountId(), orderNo, req == null ? null : req.content()));
    }

    static OrderRemarkItem item(OpsOrderApi.OrderRemarkView v) {
        return new OrderRemarkItem(String.valueOf(v.id()), String.valueOf(v.operatorId()), v.content(), v.createdAt());
    }

    @Operation(summary = "导出订单 CSV（筛选同订单列表；行数上限可配置、缺省 10000；记审计 trade:order:export；响应头 X-Content-SHA256）")
    @GetMapping("/orders.csv")
    @RequirePermission(Permissions.TRADE_ORDER_READ)
    ResponseEntity<byte[]> export(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String parentOrderNo,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) List<String> statuses,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            @RequestParam(required = false) String product,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String sellerId,
            HttpServletRequest http) {
        Set<OrderStatus> st = statuses == null || statuses.isEmpty()
                ? Set.of()
                : statuses.stream()
                        .map(OrderAdminController::status)
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(OrderStatus.class)));
        OpsOrderApi.OpsOrderQuery q = new OpsOrderApi.OpsOrderQuery(
                OrderAdminController.blank(orderNo),
                OrderAdminController.blank(parentOrderNo),
                userId == null || userId.isBlank() ? null : OrderAdminController.id(userId),
                null,
                st,
                createdFrom,
                createdTo,
                null,
                OrderAdminController.blank(product),
                OrderAdminController.blank(tag),
                OrderAdminController.blank(sellerId) == null ? null : OrderAdminController.id(sellerId));
        List<OpsOrderApi.OrderExportRow> rows = ops.export(q, limits.maxRows());
        String content = csv(rows);
        String sha = Csv.sha256(content);
        long operator = Auth.admin(http).accountId();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("statuses", st.stream().map(Enum::name).sorted().toList());
        detail.put("createdFrom", createdFrom == null ? null : createdFrom.toString());
        detail.put("createdTo", createdTo == null ? null : createdTo.toString());
        detail.put("product", OrderAdminController.blank(product));
        detail.put("tag", OrderAdminController.blank(tag));
        detail.put("sellerId", OrderAdminController.blank(sellerId));
        detail.put("rows", rows.size());
        detail.put("sha256", sha);
        tx.executeWithoutResult(s -> audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                "trade:order:export",
                "ORDER",
                "EXPORT",
                detail,
                null,
                http.getRemoteAddr())));
        String filename = "orders-"
                + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                        .withZone(ZoneOffset.UTC)
                        .format(Instant.now()) + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Content-SHA256", sha)
                .body(content.getBytes(StandardCharsets.UTF_8));
    }

    static String csv(List<OpsOrderApi.OrderExportRow> rows) {
        Csv csv = new Csv()
                .header(
                        "order_no",
                        "parent_order_no",
                        "status",
                        "buyer",
                        "item_count",
                        "item_amount",
                        "discount",
                        "freight",
                        "shipping_discount",
                        "tax",
                        "regulatory_fee",
                        "pay_amount",
                        "refunded_amount",
                        "currency",
                        "ship_to_state",
                        "ship_to_zip3",
                        "created_at",
                        "paid_at",
                        "shipped_at",
                        "delivered_at",
                        "closed_at");
        for (OpsOrderApi.OrderExportRow r : rows) {
            csv.row(
                    r.orderNo(),
                    r.parentOrderNo(),
                    r.status().name(),
                    r.buyerMasked(),
                    r.itemCount(),
                    amount(r.itemAmount()),
                    amount(r.discount()),
                    amount(r.freight()),
                    amount(r.shippingDiscount()),
                    amount(r.tax()),
                    amount(r.regulatoryFee()),
                    amount(r.payAmount()),
                    amount(r.refundedAmount()),
                    r.payAmount() == null
                            ? SiteContext.currencyCode()
                            : r.payAmount().currency().getCurrencyCode(),
                    r.shipToState(),
                    r.shipToZip3(),
                    r.createdAt(),
                    r.paidAt(),
                    r.shippedAt(),
                    r.deliveredAt(),
                    r.closedAt());
        }
        return csv.content();
    }

    private static String amount(Money m) {
        return m == null ? "" : m.toPlainString();
    }
}
