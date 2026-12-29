package com.yuanyuan.trade.application.address;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.Allocator;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.application.address.AddressChangeService.FeeEntry;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.application.tax.GroupTaxes;
import com.yuanyuan.trade.application.tax.TaxRecalcService;
import com.yuanyuan.trade.domain.AddressChangeMath;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.infrastructure.AddressChangeMapper;
import com.yuanyuan.trade.infrastructure.AddressChangeRow;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 改地址试算（从 {@link AddressChangeService} 拆出；previewAddressChange 与 changeAddress 共用，只读、不在本地事务内）。
 * 专题“交易状态机与钱货一致性”§8、“价格与金额一致性”§5.1；变更 iteration-3 #23、#104：
 *
 * <ol>
 *   <li>可改判定（父单维度）：已付款、全部实物子单待发货且未出库（交易 outbound_at + 履约 checkAddressModifiable）、无取消请求与进行中售后、
 *       次数未满、新地址可达（PO Box / APO / FPO、履约 verifyAddress）
 *   <li>运费：按“卖家 + 配送方 + 配送方式”重算一次并按重量分摊到子单（与下单同口径，多仓不重复收费）；运费优惠不超过新运费
 *   <li>税：按父单用新地址重算销售税与州规定费用（TaxProvider.quote；引擎不可用时按州基础税率降级）
 *   <li>差额：{@link AddressChangeMath#diff}——任一子单费用上涨整单拒绝（一期只退不补），否则逐子单记退款拆分；旧值取上一次改地址后的有效金额
 *   <li>预计送达按原发货仓、原付款时间重算（拿不到分配沿用原承诺）
 * </ol>
 */
@Component
class AddressChangePlanner {

    private static final Logger log = LoggerFactory.getLogger(AddressChangePlanner.class);

    /** 试算结果。 */
    record Plan(
            boolean modifiable,
            String reasonCode,
            Map<String, Object> details,
            List<FeeEntry> entries,
            BigDecimal refund,
            LocalDate newLatest,
            Map<String, LocalDate[]> newPromises,
            int addressVersion,
            int remaining) {}

    private final OrderLines orders;
    private final AddressChangeMapper changes;
    private final FulfillmentApi fulfillment;
    private final ServiceAppointmentApi appointments;
    private final OfferInternalApi offers;
    private final StockApi stock;
    private final TaxProvider tax;
    private final TaxRecalcService taxRequests;
    private final SysConfig config;
    private final Clock clock;

    AddressChangePlanner(
            ServiceAppointmentApi appointments,
            OrderLines orders,
            AddressChangeMapper changes,
            FulfillmentApi fulfillment,
            OfferInternalApi offers,
            StockApi stock,
            TaxProvider tax,
            TaxRecalcService taxRequests,
            SysConfig config,
            Clock clock) {
        this.orders = orders;
        this.changes = changes;
        this.appointments = appointments;
        this.fulfillment = fulfillment;
        this.offers = offers;
        this.stock = stock;
        this.tax = tax;
        this.taxRequests = taxRequests;
        this.config = config;
        this.clock = clock;
    }

    Plan plan(ParentOrderRow p, ReceiverSnapshot neu) {
        int max = config.getInt("trade.address-change.max", 2);
        int count = p.addressChangeCount == null ? 0 : p.addressChangeCount;
        int remaining = Math.max(0, max - count);
        List<TradeOrderRow> subs = physical(p.parentOrderNo);
        int version = subs.isEmpty() || subs.getFirst().addressVersion == null ? 1 : subs.getFirst().addressVersion;
        String rejected = rejectReason(p, subs, neu, count >= max);
        if (rejected != null) {
            return "LIMIT_REACHED".equals(rejected)
                    // 带上当前上限，执行侧的错误文案与可执行操作的不可用原因一致（上限可热调）
                    ? new Plan(
                            false, rejected, Map.of("max", max), List.of(), BigDecimal.ZERO, null, Map.of(), version, 0)
                    : reject(rejected, version, remaining);
        }
        Map<String, Money> freight = freight(subs, neu);
        if (freight == null) {
            return reject("UNDELIVERABLE", version, remaining);
        }
        Map<String, AddressChangeMath.Amounts> before = before(p.parentOrderNo, subs);
        TaxProvider.TaxQuote q = quoteTax(p, subs, neu, freight, before);
        List<FeeEntry> entries = new ArrayList<>();
        BigDecimal refund = BigDecimal.ZERO;
        for (TradeOrderRow o : subs) {
            TaxProvider.GroupTax g = q.groups().stream()
                    .filter(x -> o.orderNo.equals(x.groupKey()))
                    .findFirst()
                    .orElse(null);
            AddressChangeMath.Diff d = AddressChangeMath.diff(
                    before.get(o.orderNo), freight.get(o.orderNo).amount(), GroupTaxes.tax(g), GroupTaxes.fee(g));
            if (d.increased()) {
                // 一期只退不补：任一子单费用上涨整单拒绝，details 告诉买家哪张子单涨了多少
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("orderNo", o.orderNo);
                details.put("increase", d.freightDiff().add(d.taxDiff()).toPlainString());
                return new Plan(
                        false,
                        "FEE_INCREASED",
                        details,
                        List.of(),
                        BigDecimal.ZERO,
                        null,
                        Map.of(),
                        version,
                        remaining);
            }
            refund = refund.add(d.refund());
            entries.add(feeEntry(o.orderNo, d));
        }
        if (entries.stream().filter(e -> e.refund().signum() > 0).count() > 1
                && SiteContext.chinaSite()
                && subs.stream().anyMatch(o -> o.cooperationMode == CooperationMode.MARKETPLACE)) {
            return reject("NOT_MODIFIABLE", version, remaining); // 差额要从几个商家的账户分别退，一次改地址只退一笔
        }
        Map<String, LocalDate[]> promises = promises(subs, neu);
        LocalDate latest = promises.values().stream()
                .map(v -> v[1])
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElse(null);
        return new Plan(true, null, Map.of(), entries, refund, latest, promises, version, remaining);
    }

    /**
     * 可改判定：按设计的优先级给出第一个不满足的原因码，全部满足返回 null。新地址这里只看分类与履约校验，运费模板是否可达在算运费时判定。
     */
    private String rejectReason(
            ParentOrderRow p, List<TradeOrderRow> subs, ReceiverSnapshot neu, boolean limitReached) {
        if (subs.isEmpty()
                || !PayStatus.PAID.is(p.payStatus)
                || subs.stream().anyMatch(o -> !OrderStatus.WAIT_SHIP.name().equals(o.status))) {
            return "NOT_MODIFIABLE";
        }
        if (subs.stream().anyMatch(o -> o.cancelRequestNo != null || "IN_PROGRESS".equals(o.aftersaleStatus))) {
            return "AFTERSALE_IN_PROGRESS";
        }
        if (subs.stream().anyMatch(o -> o.outboundAt != null)
                || subs.stream().anyMatch(o -> !fulfillment.checkAddressModifiable(o.orderNo))) {
            return "OUTBOUND";
        }
        if (limitReached) {
            return "LIMIT_REACHED";
        }
        if (neu == null || neu.poBox() || neu.military() || !AddressChangeRules.deliverableShape(neu)) {
            return "UNDELIVERABLE";
        }
        FulfillmentApi.AddressCheckView check = fulfillment.verifyAddress(AddressChangeRules.address(neu));
        if (check != null && (!check.deliverable() || check.poBox() || check.military())) {
            return "UNDELIVERABLE";
        }
        return serviceCovered(subs, neu) ? null : "SERVICE_NOT_COVERED";
    }

    /** 含上门服务的子单：新地址须有服务方覆盖（专题“交易状态机与钱货一致性”§8.3）；覆盖时履约释放旧时段并引导重新预约。 */
    private boolean serviceCovered(List<TradeOrderRow> subs, ReceiverSnapshot neu) {
        for (TradeOrderRow o : subs) {
            if (!"PHYSICAL_WITH_INSTALL".equals(o.orderFlowType)) {
                continue;
            }
            List<ServiceAppointmentApi.ServiceNeed> needs = appointments.listByOrder(o.orderNo).stream()
                    .filter(w -> !WorkOrderStatus.valueOf(w.status()).terminal())
                    .map(w -> new ServiceAppointmentApi.ServiceNeed(w.serviceType(), java.util.Set.of()))
                    .toList();
            if (needs.isEmpty()) {
                continue;
            }
            ServiceAppointmentApi.CoverageView v =
                    appointments.checkCoverage(new ServiceAppointmentApi.CoverageQuery(neu.zip(), neu.state(), needs));
            if (needs.stream().anyMatch(n -> !v.covers(n.serviceType()))) {
                return false;
            }
        }
        return true;
    }

    /** 新地址下按父单重算税：运费计税基数 = 新运费 − min(原运费优惠, 新运费)（运费优惠不超过新运费）。 */
    private TaxProvider.TaxQuote quoteTax(
            ParentOrderRow p,
            List<TradeOrderRow> subs,
            ReceiverSnapshot neu,
            Map<String, Money> freight,
            Map<String, AddressChangeMath.Amounts> before) {
        Map<String, Money> taxBase = new LinkedHashMap<>();
        Set<String> only = new LinkedHashSet<>();
        for (TradeOrderRow o : subs) {
            BigDecimal newFreight = freight.get(o.orderNo).amount();
            BigDecimal promoCap = before.get(o.orderNo).shippingPromo().abs().min(newFreight);
            taxBase.put(o.orderNo, Money.of(newFreight.subtract(promoCap), SiteContext.currency()));
            only.add(o.orderNo);
        }
        return tax.quote(
                taxRequests.request(p.parentOrderNo, AddressChangeRules.taxAddress(neu), taxBase, "CONFIRM", only));
    }

    private static FeeEntry feeEntry(String orderNo, AddressChangeMath.Diff d) {
        return new FeeEntry(
                orderNo,
                d.freightDiff(),
                d.taxDiff(),
                d.refund(),
                d.freightRefund(),
                d.promoRefund(),
                d.taxRefund(),
                d.feeRefund(),
                d.after().freight(),
                d.after().shippingPromo(),
                d.after().tax(),
                d.after().fee());
    }

    static Plan reject(String reason, int version, int remaining) {
        return new Plan(false, reason, Map.of(), List.of(), BigDecimal.ZERO, null, Map.of(), version, remaining);
    }

    /**
     * 新地址下各子单运费（按“卖家 + 配送方 + 配送方式”一次计算、按重量分摊）；任一分组不可达返回 null。
     *
     * <p>与结算口径一致（变更 iteration-5 #844）：结算时运费在赠品加入之前算（OrderPromotionStep 早于 GiftStep），
     * 赠品不计运费行、不参与重量分摊；只有赠品的子单（赠品与主商品不同仓拆出来的）运费为 0、不参与分组。
     */
    private Map<String, Money> freight(List<TradeOrderRow> subs, ReceiverSnapshot to) {
        FreightGroups fg = freightGroups(subs);
        Map<String, List<TradeOrderRow>> groups = fg.groups();
        Map<String, Money> out = fg.out();
        if (groups.isEmpty()) {
            return out;
        }
        Map<Long, OfferInternalApi.OfferSnapshotView> current = currentOffers(fg.offerIds());
        FreightQueries fq = freightQueries(groups, fg.items(), current, to);
        return quoteAndAllocate(groups, fq.queries(), fq.weights(), out);
    }

    /** 按“卖家 + 配送方 + 配送方式”分组的子单、已定为 0 的运费、各子单计运费的行与涉及的 offer。 */
    private record FreightGroups(
            Map<String, List<TradeOrderRow>> groups,
            Map<String, Money> out,
            Map<String, List<OrderItemRow>> items,
            Set<Long> offerIds) {}

    /** 运费查询与各子单的计费重量。 */
    private record FreightQueries(List<FulfillmentApi.FreightQuery> queries, Map<String, BigDecimal> weights) {}

    /** 子单分组：服务方配送与只有赠品的子单运费直接记 0，其余按“卖家 + 配送方 + 配送方式”分组。 */
    private FreightGroups freightGroups(List<TradeOrderRow> subs) {
        Map<String, List<TradeOrderRow>> groups = new LinkedHashMap<>();
        Map<String, Money> out = new LinkedHashMap<>();
        Map<String, List<OrderItemRow>> items = new HashMap<>();
        Set<Long> offerIds = new LinkedHashSet<>();
        for (TradeOrderRow o : subs) {
            // 服务方配送的子单不收快递运费（配送费含在服务费内，变更 iteration-5 #123、#287）：换地址也不按快递重算
            if ("PROVIDER_DELIVERY".equals(o.shipMode)) {
                out.put(o.orderNo, Money.of(BigDecimal.ZERO, SiteContext.currency()));
                continue;
            }
            List<OrderItemRow> all = orders.itemsOf(o.orderNo);
            if (giftOnly(all)) {
                out.put(o.orderNo, Money.of(BigDecimal.ZERO, SiteContext.currency()));
                continue;
            }
            List<OrderItemRow> rows = freightItems(all);
            items.put(o.orderNo, rows);
            rows.forEach(i -> offerIds.add(i.offerId));
            groups.computeIfAbsent(o.sellerId + ":" + o.deliveryBy + ":" + o.shippingMethod, k -> new ArrayList<>())
                    .add(o);
        }
        return new FreightGroups(groups, out, items, offerIds);
    }

    /** 取 offer 当前快照（下单快照缺重量与运费模板时用）。 */
    private Map<Long, OfferInternalApi.OfferSnapshotView> currentOffers(Set<Long> offerIds) {
        Map<Long, OfferInternalApi.OfferSnapshotView> current = new HashMap<>();
        if (!offerIds.isEmpty()) {
            for (OfferInternalApi.OfferSnapshotView v : offers.batchGetOfferSnapshot(new ArrayList<>(offerIds))) {
                current.put(v.offerId(), v);
            }
        }
        return current;
    }

    /** 每个分组一条运费查询（新地址），同时累计各子单的计费重量（重量优先取下单快照）。 */
    private static FreightQueries freightQueries(
            Map<String, List<TradeOrderRow>> groups,
            Map<String, List<OrderItemRow>> items,
            Map<Long, OfferInternalApi.OfferSnapshotView> current,
            ReceiverSnapshot to) {
        List<FulfillmentApi.FreightQuery> queries = new ArrayList<>();
        Map<String, BigDecimal> weights = new HashMap<>();
        for (Map.Entry<String, List<TradeOrderRow>> e : groups.entrySet()) {
            TradeOrderRow first = e.getValue().getFirst();
            List<FulfillmentApi.FreightLine> lines = new ArrayList<>();
            for (TradeOrderRow o : e.getValue()) {
                BigDecimal w = BigDecimal.ZERO;
                for (OrderItemRow i : items.get(o.orderNo)) {
                    OrderSnapshots.OfferSnapshot os =
                            TradeJson.read(i.offerSnapshot, OrderSnapshots.OfferSnapshot.class);
                    OfferInternalApi.OfferSnapshotView cur = current.get(i.offerId);
                    BigDecimal weight =
                            os != null && os.weightLb() != null ? os.weightLb() : cur == null ? null : cur.weightLb();
                    lines.add(new FulfillmentApi.FreightLine(
                            i.offerId,
                            new com.yuanyuan.common.Quantity(i.quantity),
                            null,
                            weight,
                            cur == null ? null : cur.freightTemplateId()));
                    if (weight != null) {
                        w = w.add(weight.multiply(i.quantity));
                    }
                }
                weights.put(o.orderNo, w);
            }
            queries.add(new FulfillmentApi.FreightQuery(
                    e.getKey(),
                    first.sellerId,
                    DeliveryBy.orPlatform(first.deliveryBy),
                    to.state(),
                    to.zip(),
                    first.shippingMethod == null ? "STANDARD" : first.shippingMethod,
                    lines,
                    to.regionCode()));
        }
        return new FreightQueries(queries, weights);
    }

    /** 一次询价后按重量把各分组运费分摊到子单（全为 0 时均分）；任一分组不可达返回 null。 */
    private Map<String, Money> quoteAndAllocate(
            Map<String, List<TradeOrderRow>> groups,
            List<FulfillmentApi.FreightQuery> queries,
            Map<String, BigDecimal> weights,
            Map<String, Money> out) {
        Map<String, FulfillmentApi.FreightQuote> quotes = new HashMap<>();
        for (FulfillmentApi.FreightQuote fq : fulfillment.calculateFreight(queries)) {
            quotes.put(fq.queryKey(), fq);
        }
        for (Map.Entry<String, List<TradeOrderRow>> e : groups.entrySet()) {
            FulfillmentApi.FreightQuote fq = quotes.get(e.getKey());
            if (fq == null || !fq.deliverable()) {
                return null;
            }
            List<BigDecimal> ws = new ArrayList<>();
            for (TradeOrderRow o : e.getValue()) {
                ws.add(weights.get(o.orderNo));
            }
            if (ws.stream().allMatch(w -> w.signum() == 0)) {
                ws.replaceAll(w -> BigDecimal.ONE);
            }
            List<Money> parts = Allocator.allocate(fq.freight(), ws);
            for (int i = 0; i < e.getValue().size(); i++) {
                out.put(e.getValue().get(i).orderNo, parts.get(i));
            }
        }
        return out;
    }

    /** 计运费的行：去掉服务行与赠品行（与结算一致，赠品不计运费）。 */
    static List<OrderItemRow> freightItems(List<OrderItemRow> rows) {
        return rows.stream()
                .filter(i -> !ItemType.SERVICE.name().equals(i.itemType)
                        && !ItemType.GIFT.name().equals(i.itemType))
                .toList();
    }

    /** 子单只有赠品（服务行不算）：结算时这类拆单运费为 0，换地址也是 0。 */
    static boolean giftOnly(List<OrderItemRow> rows) {
        boolean anyGift = false;
        for (OrderItemRow i : rows) {
            if (ItemType.GIFT.name().equals(i.itemType)) {
                anyGift = true;
            } else if (!ItemType.SERVICE.name().equals(i.itemType)) {
                return false;
            }
        }
        return anyGift;
    }

    /** 每个子单的旧值：上一次改地址后的有效金额，第一次取下单金额明细。 */
    private Map<String, AddressChangeMath.Amounts> before(String parentOrderNo, List<TradeOrderRow> subs) {
        Map<String, AddressChangeMath.Amounts> out = new LinkedHashMap<>();
        AddressChangeRow last = changes.selectOne(new QueryWrapper<AddressChangeRow>()
                .eq("parent_order_no", parentOrderNo)
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("LIMIT 1"));
        Map<String, FeeEntry> previous = new HashMap<>();
        if (last != null) {
            for (FeeEntry e : AddressChangeService.feeEntries(last.feeDiffs)) {
                previous.put(e.orderNo(), e);
            }
        }
        for (TradeOrderRow o : subs) {
            FeeEntry prev = previous.get(o.orderNo);
            if (prev != null) {
                out.put(
                        o.orderNo,
                        new AddressChangeMath.Amounts(
                                prev.afterFreight(), prev.afterShippingPromo(), prev.afterTax(), prev.afterFee()));
                continue;
            }
            BigDecimal freight = BigDecimal.ZERO;
            BigDecimal promo = BigDecimal.ZERO;
            BigDecimal fee = BigDecimal.ZERO;
            BigDecimal taxSum = BigDecimal.ZERO;
            for (AmountDetailRow d : orders.detailsOf(o.orderNo)) {
                switch (d.type) {
                    case "FREIGHT" -> freight = freight.add(d.amount);
                    case "SHIPPING_PROMO" -> promo = promo.add(d.amount);
                    case "REGULATORY_FEE" -> fee = fee.add(d.amount);
                    case "TAX" -> taxSum = taxSum.add(d.amount);
                    default -> {}
                }
            }
            out.put(o.orderNo, new AddressChangeMath.Amounts(freight, promo, taxSum, fee));
        }
        return out;
    }

    /** 新地址下的预计送达（原发货仓、原付款时间；拿不到分配时沿用原承诺）。 */
    private Map<String, LocalDate[]> promises(List<TradeOrderRow> subs, ReceiverSnapshot to) {
        Map<String, LocalDate[]> out = new LinkedHashMap<>();
        for (TradeOrderRow o : subs) {
            LocalDate[] v = {o.promisedDeliveryFrom, o.promisedDeliveryTo};
            try {
                StockApi.WarehouseBrief w = stock.getAllocations(o.orderNo).stream()
                        .map(StockApi.AllocationView::warehouse)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null);
                if (w != null) {
                    FulfillmentApi.DeliveryEstimate est =
                            fulfillment.estimateDelivery(new FulfillmentApi.EstimateDeliveryQuery(
                                    List.of(new FulfillmentApi.EstimateWarehouse(
                                            w.id(), w.postalCode(), w.timezone(), w.cutoffTime(), w.handlingDays())),
                                    to.zip(),
                                    o.shippingMethod == null ? "STANDARD" : o.shippingMethod,
                                    o.paidAt == null ? clock.instant() : o.paidAt.toInstant(ZoneOffset.UTC),
                                    to.regionCode()));
                    if (est != null) {
                        v = new LocalDate[] {est.earliest(), est.latest()};
                    }
                }
            } catch (RuntimeException e) {
                log.warn("delivery estimate for address change failed, keep the original promise: order={}", o.orderNo);
            }
            out.put(o.orderNo, v);
        }
        return out;
    }

    List<TradeOrderRow> physical(String parentOrderNo) {
        return orders.ordersOf(parentOrderNo).stream()
                .filter(o -> o.fulfillmentType == FulfillmentType.PHYSICAL
                        && !OrderStatus.CLOSED.name().equals(o.status))
                .toList();
    }
}
