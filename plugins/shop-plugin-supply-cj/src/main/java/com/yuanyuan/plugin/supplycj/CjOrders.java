package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.supply.CostBreakdown;
import com.yuanyuan.spi.supply.LineCost;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplierShipment;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** 订单查询（详情、按单号查列表）与订单报文 → 标准模型。 */
final class CjOrders {

    private CjOrders() {}

    /** 订单详情；不存在为空。 */
    static Optional<JsonNode> detail(CjHttp.Session s, String orderId) {
        CjHttp.CjResponse r =
                s.get("getOrderDetail", "shopping/order/getOrderDetail", CjHttp.query("orderId", orderId), 0, false);
        if (r.code() == CjErrors.ORDER_NOT_FOUND
                || (r.ok() && (r.data() == null || r.data().isNull()))) {
            return Optional.empty();
        }
        return Optional.of(s.require(r, "getOrderDetail", false));
    }

    /** 按平台采购单号（CJ 的 orderNumber）查订单列表的第一条；没有为空。 */
    static Optional<JsonNode> byOrderNumber(CjHttp.Session s, String orderNumber) {
        CjHttp.CjResponse r = s.get(
                "orderList",
                "shopping/order/list",
                CjHttp.query("orderNumber", orderNumber, "pageNum", "1", "pageSize", "10"),
                0,
                false);
        JsonNode d = s.require(r, "orderList", false);
        JsonNode list = d == null ? null : (d.isArray() ? d : d.get("list"));
        // 只认单号完全相同的：列表项没带单号或接口没按单号过滤时宁可查无（核心从头重提，CJ 以 1603003 回显已有订单），不能把别的订单当成本单
        for (JsonNode o : CjCodec.list(list)) {
            if (orderNumber.equals(orderNumberOf(o))) {
                return Optional.of(o);
            }
        }
        return Optional.empty();
    }

    static String orderIdOf(JsonNode o) {
        String id = CjCodec.text(o, "orderId");
        return id != null ? id : CjCodec.text(o, "cjOrderId");
    }

    static String orderNumberOf(JsonNode o) {
        String n = CjCodec.text(o, "orderNum");
        return n != null ? n : CjCodec.text(o, "orderNumber");
    }

    static String status(JsonNode o) {
        return CjCodec.text(o, "orderStatus", "");
    }

    static boolean paidBefore(JsonNode o) {
        return CjCodec.text(o, "paymentDate") != null || CjCodec.text(o, "payDate") != null;
    }

    /** 订单报文 → 视图（引用的采购单号以调用方给的为准）。 */
    static SupplierOrderView view(JsonNode o, String purchaseOrderNo, List<PurchaseLine> lines) {
        String st = status(o);
        String sub = CjCodec.text(o, "subStatus");
        boolean partial = "true".equalsIgnoreCase(CjCodec.text(o, "partiallyShipped", ""));
        SupplierOrderRef ref = new SupplierOrderRef(orderIdOf(o), purchaseOrderNo, refAttributes(o));
        // 已付给实际成本；待付款（父单已生成、应付已定）给应付拆分，核心付款前按货款与运费分开校验（S3c，platform-spi #348）
        CostBreakdown cost = CjStatusMapping.paid(st) || "UNPAID".equals(CjCodec.upper(st)) ? cost(o, lines) : null;
        List<SupplierShipment> shipments = new ArrayList<>();
        String track = CjCodec.text(o, "trackNumber");
        if (track != null) {
            shipments.add(new SupplierShipment(
                    track, carrier(o), "", List.of(), CjCodec.instant(CjCodec.text(o, "deliveryDate")), Map.of()));
        }
        return new SupplierOrderView(
                ref,
                CjStatusMapping.map(st, sub, partial),
                CjStatusMapping.raw(st, sub, paidBefore(o)),
                cost,
                shipments,
                CjCodec.instant(CjCodec.text(o, "updateDate")),
                Map.of());
    }

    static Map<String, String> refAttributes(JsonNode o) {
        Map<String, String> m = new LinkedHashMap<>();
        String shipments = CjCodec.text(o, "shipmentOrderId");
        if (shipments != null) {
            m.put("shipmentOrderId", shipments);
        }
        return m;
    }

    /** 承运商名称：优先末程承运商（trackingProvider），没有时用 CJ 物流方式名。 */
    static String carrier(JsonNode o) {
        String p = CjCodec.text(o, "trackingProvider");
        return p != null ? p : CjCodec.text(o, "logisticName", "");
    }

    /**
     * 实际成本：货款（非包装行单价 × 数量，没有行时取 productAmount）、运费 postageAmount、税 taxAmount；CJ 自动追加的包装行（{@code isPackaging}）
     * 与其余差额计入 other，合计等于 orderAmount（待定 S5-2）。行成本只给能按变体唯一对回平台行的行。
     */
    static CostBreakdown cost(JsonNode o, List<PurchaseLine> lines) {
        CjCodec.requireUsd(o);
        Money shipping = CjCodec.usdOrZero(o, "postageAmount");
        Money tax = CjCodec.usdOrZero(o, "taxAmount");
        Map<String, PurchaseLine> byVid = new HashMap<>();
        Map<String, Integer> vidCount = new HashMap<>();
        for (PurchaseLine l : lines == null ? List.<PurchaseLine>of() : lines) {
            byVid.put(l.sourceVariantId(), l);
            vidCount.merge(l.sourceVariantId(), 1, Integer::sum);
        }
        Money goods = Money.zero();
        boolean hasLines = false;
        List<LineCost> lineCosts = new ArrayList<>();
        for (JsonNode p : CjCodec.list(o.get("productList"))) {
            if ("true".equalsIgnoreCase(CjCodec.text(p, "isPackaging", ""))) {
                continue;
            }
            Money price = CjCodec.usd(p, "sellPrice");
            long qty = CjCodec.longValue(p, "quantity", 0);
            if (price == null || qty <= 0) {
                continue;
            }
            hasLines = true;
            goods = goods.plus(price.times(qty));
            String vid = CjCodec.text(p, "vid");
            PurchaseLine l = vid == null ? null : byVid.get(vid);
            if (l != null && vidCount.get(vid) == 1) {
                lineCosts.add(new LineCost(l.lineNo(), vid, (int) qty, price));
            }
        }
        if (!hasLines) {
            goods = CjCodec.usdOrZero(o, "productAmount");
        }
        Money total = CjCodec.usd(o, "orderAmount");
        if (total == null) {
            total = goods.plus(shipping).plus(tax).plus(packaging(o));
        }
        Money other = total.minus(goods).minus(shipping).minus(tax);
        if (other.isNegative()) {
            goods = total.minus(shipping).minus(tax).max(Money.zero());
            other = total.minus(goods).minus(shipping).minus(tax).max(Money.zero());
            lineCosts = List.of();
        }
        return new CostBreakdown(goods, shipping, tax, other, lineCosts);
    }

    private static Money packaging(JsonNode o) {
        Money sum = Money.zero();
        for (JsonNode p : CjCodec.list(o.get("productList"))) {
            if ("true".equalsIgnoreCase(CjCodec.text(p, "isPackaging", ""))) {
                Money price = CjCodec.usd(p, "sellPrice");
                if (price != null) {
                    sum = sum.plus(price.times(Math.max(1, CjCodec.longValue(p, "quantity", 1))));
                }
            }
        }
        return sum;
    }

    static BigDecimal amount(JsonNode o, String field) {
        Money m = CjCodec.usd(o, field);
        return m == null ? null : m.amount();
    }
}
