package com.yuanyuan.trade.application.address;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.trade.OrderAddressChanged;
import com.yuanyuan.events.trade.OrderFeeDiffBrief;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.pricing.core.Allocator;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.application.checkout.CheckoutCalculator;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.application.order.OrderViews;
import com.yuanyuan.trade.application.tax.TaxRecalcService;
import com.yuanyuan.trade.domain.AddressChangeMath;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.infrastructure.AddressChangeMapper;
import com.yuanyuan.trade.infrastructure.AddressChangeRow;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * 付款后改收货地址（交易“付款后改收货地址”；专题“交易状态机与钱货一致性”§8；“价格与金额一致性”§5.1；变更 iteration-3 #23、#104）。
 *
 * <ol>
 *   <li>试算（previewAddressChange 与 changeAddress 共用）：父单维度，全部实物子单待发货且未出库（交易 outbound_at + 履约 checkAddressModifiable）、
 *       次数未满、新地址可达（地址分类 PO Box / APO / FPO、履约 verifyAddress、运费模板可达）；按“卖家 + 配送方 + 配送方式”重算运费并按重量分摊到子单，
 *       运费优惠不超过新运费；按父单用新地址重算销售税与州规定费用（TaxProvider.quote，引擎不可用时按州基础税率降级）；预计送达按原发货仓重算
 *   <li>改：OrderActionPolicy（MODIFY_ADDRESS）→ RiskApi.assess（ORDER_ADDRESS_CHANGE；CHALLENGE 须带通过验证的 challengeToken，BLOCK 拒绝，
 *       原因码 MANUAL_REVIEW 时履约加风控暂停）→ 履约 updateReceiver 逐个更新发货单（失败则把已更新的按旧地址回滚，整单拒绝）→
 *       本地事务：order_address_change（新旧地址 AES-GCM 密文）、各子单收货快照与 address_version + 1、父单次数 + 1、订单日志、OrderAddressChanged
 *       （运营另记审计）→ 事务外以变更单号发起差额退款（PaymentApi.refund，ADDRESS_CHANGE；监听 OrderAddressChanged 兜底重试）
 *   <li>RefundSucceeded(ADDRESS_CHANGE) 后写退款账本并逐子单发 OrderAdjustmentRefunded（{@link AddressRefundListener}）；税务交易按新地址调整由
 *       {@link AddressRefundListener} 监听 OrderAddressChanged 调 TaxProvider.adjust
 * </ol>
 * 外部调用（风控、履约、支付、税务）都不在本地事务内。
 */
@Service
public class AddressChangeService {

    private static final Logger log = LoggerFactory.getLogger(AddressChangeService.class);

    /** fee_diffs 每个子单一条（after* 为本次改后的有效金额，下一次改地址以它为旧值）。 */
    public record FeeEntry(
            String orderNo,
            BigDecimal freightDiff,
            BigDecimal taxDiff,
            BigDecimal refund,
            BigDecimal freightRefund,
            BigDecimal promoRefund,
            BigDecimal taxRefund,
            BigDecimal feeRefund,
            BigDecimal afterFreight,
            BigDecimal afterShippingPromo,
            BigDecimal afterTax,
            BigDecimal afterFee) {}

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
    private final OrderViews views;
    private final OrderActionPolicy policy;
    private final OrderProgressMapper progress;
    private final AddressChangeMapper changes;
    private final CheckoutCalculator calculator;
    private final FulfillmentApi fulfillment;
    private final OfferInternalApi offers;
    private final StockApi stock;
    private final TaxProvider tax;
    private final TaxRecalcService taxRequests;
    private final RiskApi risk;
    private final PaymentApi payment;
    private final AuditApi audit;
    private final SecretCipher cipher;
    private final SysConfig config;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;

    AddressChangeService(
            OrderLines orders,
            OrderViews views,
            OrderActionPolicy policy,
            OrderProgressMapper progress,
            AddressChangeMapper changes,
            CheckoutCalculator calculator,
            FulfillmentApi fulfillment,
            OfferInternalApi offers,
            StockApi stock,
            TaxProvider tax,
            TaxRecalcService taxRequests,
            RiskApi risk,
            PaymentApi payment,
            AuditApi audit,
            SecretCipher cipher,
            SysConfig config,
            IdGenerator ids,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock) {
        this.orders = orders;
        this.views = views;
        this.policy = policy;
        this.progress = progress;
        this.changes = changes;
        this.calculator = calculator;
        this.fulfillment = fulfillment;
        this.offers = offers;
        this.stock = stock;
        this.tax = tax;
        this.taxRequests = taxRequests;
        this.risk = risk;
        this.payment = payment;
        this.audit = audit;
        this.cipher = cipher;
        this.config = config;
        this.ids = ids;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 买家

    public BuyerOrderApi.AddressChangePreview previewForBuyer(long userId, String parentOrderNo, long addressId) {
        ParentOrderRow p = ownedParent(userId, parentOrderNo);
        ReceiverSnapshot neu = calculator.receiver(userId, addressId);
        return preview(plan(p, neu));
    }

    public BuyerOrderApi.AddressChangeResult changeByBuyer(BuyerOrderApi.ChangeAddressCommand cmd) {
        ParentOrderRow p = ownedParent(cmd.userId(), cmd.parentOrderNo());
        String requestId = requestKey("B:" + cmd.requestId());
        BuyerOrderApi.AddressChangeResult done = replay(requestId, p.parentOrderNo);
        if (done != null) {
            return done;
        }
        ReceiverSnapshot neu = calculator.receiver(cmd.userId(), cmd.addressId());
        return change(
                p,
                neu,
                requestId,
                cmd.expectedVersion(),
                Viewer.BUYER,
                cmd.userId(),
                null,
                cmd.challengeToken(),
                cmd.clientIp(),
                cmd.deviceId(),
                "WEB");
    }

    public BuyerOrderApi.AddressChangePreview previewForOps(String parentOrderNo, ReceiverSnapshot receiver) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return preview(plan(p, verified(withCurrentContact(p, receiver))));
    }

    /** 运营代改：规则同买家，原因必填，记审计（与本地变更同一事务；差额退款在事务外）。 */
    public BuyerOrderApi.AddressChangeResult changeByOps(OpsOrderApi.ChangeAddressByOpsCommand cmd) {
        if (cmd.reason() == null || cmd.reason().isBlank()) {
            throw new BizException(TradeError.TRADE_ACTION_NOT_ALLOWED, "A reason is required.");
        }
        ParentOrderRow p = orders.parent(cmd.parentOrderNo());
        if (p == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        String requestId = requestKey("O:" + cmd.requestId());
        BuyerOrderApi.AddressChangeResult done = replay(requestId, p.parentOrderNo);
        if (done != null) {
            return done;
        }
        return change(
                p,
                verified(withCurrentContact(p, cmd.receiver())),
                requestId,
                cmd.expectedVersion(),
                Viewer.OPS,
                cmd.opsId(),
                cmd.reason(),
                null,
                null,
                null,
                "ADMIN");
    }

    // ---------------------------------------------------------------- 试算

    Plan plan(ParentOrderRow p, ReceiverSnapshot neu) {
        int max = config.getInt("trade.address-change.max", 2);
        int count = p.addressChangeCount == null ? 0 : p.addressChangeCount;
        int remaining = Math.max(0, max - count);
        List<TradeOrderRow> subs = physical(p.parentOrderNo);
        int version = subs.isEmpty() || subs.getFirst().addressVersion == null ? 1 : subs.getFirst().addressVersion;
        if (subs.isEmpty()
                || !"PAID".equals(p.payStatus)
                || subs.stream().anyMatch(o -> !OrderStatus.WAIT_SHIP.name().equals(o.status))) {
            return reject("NOT_MODIFIABLE", version, remaining);
        }
        if (subs.stream().anyMatch(o -> o.cancelRequestNo != null || "IN_PROGRESS".equals(o.aftersaleStatus))) {
            return reject("AFTERSALE_IN_PROGRESS", version, remaining);
        }
        if (subs.stream().anyMatch(o -> o.outboundAt != null)
                || subs.stream().anyMatch(o -> !fulfillment.checkAddressModifiable(o.orderNo))) {
            return reject("OUTBOUND", version, remaining);
        }
        if (count >= max) {
            return reject("LIMIT_REACHED", version, remaining);
        }
        if (neu == null || neu.poBox() || neu.military() || neu.state() == null || neu.zip() == null) {
            return reject("UNDELIVERABLE", version, remaining);
        }
        FulfillmentApi.AddressCheckView check = fulfillment.verifyAddress(FulfillmentFacade.address(neu));
        if (check != null && (!check.deliverable() || check.poBox() || check.military())) {
            return reject("UNDELIVERABLE", version, remaining);
        }
        Map<String, Money> freight = freight(subs, neu);
        if (freight == null) {
            return reject("UNDELIVERABLE", version, remaining);
        }
        Map<String, AddressChangeMath.Amounts> before = before(p.parentOrderNo, subs);
        Map<String, Money> taxBase = new LinkedHashMap<>();
        for (TradeOrderRow o : subs) {
            BigDecimal promoCap = before.get(o.orderNo)
                    .shippingPromo()
                    .abs()
                    .min(freight.get(o.orderNo).amount());
            taxBase.put(o.orderNo, Money.usd(freight.get(o.orderNo).amount().subtract(promoCap)));
        }
        Set<String> only = new LinkedHashSet<>();
        subs.forEach(o -> only.add(o.orderNo));
        TaxProvider.TaxQuote q =
                tax.quote(taxRequests.request(p.parentOrderNo, taxAddress(neu), taxBase, "CONFIRM", only));
        List<FeeEntry> entries = new ArrayList<>();
        BigDecimal refund = BigDecimal.ZERO;
        Map<String, Object> details = new LinkedHashMap<>();
        for (TradeOrderRow o : subs) {
            TaxProvider.GroupTax g = q.groups().stream()
                    .filter(x -> o.orderNo.equals(x.groupKey()))
                    .findFirst()
                    .orElse(null);
            BigDecimal newTax = BigDecimal.ZERO;
            BigDecimal newFee = BigDecimal.ZERO;
            if (g != null) {
                newTax = newTax.add(
                        g.freightTax() == null
                                ? BigDecimal.ZERO
                                : g.freightTax().amount());
                if (g.taxByLine() != null) {
                    for (Money m : g.taxByLine().values()) {
                        newTax = newTax.add(m.amount());
                    }
                }
                if (g.regulatoryFees() != null) {
                    for (Money m : g.regulatoryFees().values()) {
                        newFee = newFee.add(m.amount());
                    }
                }
            }
            AddressChangeMath.Diff d = AddressChangeMath.diff(
                    before.get(o.orderNo), freight.get(o.orderNo).amount(), newTax, newFee);
            if (d.increased()) {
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
            entries.add(new FeeEntry(
                    o.orderNo,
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
                    d.after().fee()));
        }
        Map<String, LocalDate[]> promises = promises(subs, neu);
        LocalDate latest = promises.values().stream()
                .map(v -> v[1])
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElse(null);
        return new Plan(true, null, Map.of(), entries, refund, latest, promises, version, remaining);
    }

    private static Plan reject(String reason, int version, int remaining) {
        return new Plan(false, reason, Map.of(), List.of(), BigDecimal.ZERO, null, Map.of(), version, remaining);
    }

    private static BuyerOrderApi.AddressChangePreview preview(Plan plan) {
        return new BuyerOrderApi.AddressChangePreview(
                plan.modifiable(),
                plan.reasonCode(),
                plan.entries().stream()
                        .map(e -> new BuyerOrderApi.OrderFeeDiff(
                                e.orderNo(), Money.usd(e.freightDiff()), Money.usd(e.taxDiff())))
                        .toList(),
                Money.usd(plan.refund()),
                plan.newLatest(),
                plan.addressVersion(),
                plan.remaining());
    }

    /** 新地址下各子单运费（按“卖家 + 配送方 + 配送方式”一次计算、按重量分摊）；任一分组不可达返回 null。 */
    private Map<String, Money> freight(List<TradeOrderRow> subs, ReceiverSnapshot to) {
        Map<String, List<TradeOrderRow>> groups = new LinkedHashMap<>();
        for (TradeOrderRow o : subs) {
            groups.computeIfAbsent(o.sellerId + ":" + o.deliveryBy + ":" + o.shippingMethod, k -> new ArrayList<>())
                    .add(o);
        }
        Map<String, List<OrderItemRow>> items = new HashMap<>();
        Set<Long> offerIds = new LinkedHashSet<>();
        for (TradeOrderRow o : subs) {
            List<OrderItemRow> rows = orders.itemsOf(o.orderNo).stream()
                    .filter(i -> !"SERVICE".equals(i.itemType))
                    .toList();
            items.put(o.orderNo, rows);
            rows.forEach(i -> offerIds.add(i.offerId));
        }
        Map<Long, OfferInternalApi.OfferSnapshotView> current = new HashMap<>();
        if (!offerIds.isEmpty()) {
            for (OfferInternalApi.OfferSnapshotView v : offers.batchGetOfferSnapshot(new ArrayList<>(offerIds))) {
                current.put(v.offerId(), v);
            }
        }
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
                    first.deliveryBy == null ? "PLATFORM" : first.deliveryBy,
                    to.state(),
                    to.zip(),
                    first.shippingMethod == null ? "STANDARD" : first.shippingMethod,
                    lines));
        }
        Map<String, FulfillmentApi.FreightQuote> quotes = new HashMap<>();
        for (FulfillmentApi.FreightQuote fq : fulfillment.calculateFreight(queries)) {
            quotes.put(fq.queryKey(), fq);
        }
        Map<String, Money> out = new LinkedHashMap<>();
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
            for (FeeEntry e : feeEntries(last.feeDiffs)) {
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
                                    o.paidAt == null ? clock.instant() : o.paidAt.toInstant(ZoneOffset.UTC)));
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

    // ---------------------------------------------------------------- 改

    private BuyerOrderApi.AddressChangeResult change(
            ParentOrderRow p,
            ReceiverSnapshot neu,
            String requestId,
            int expectedVersion,
            Viewer viewer,
            long operatorId,
            String reason,
            String challengeToken,
            String ip,
            String deviceId,
            String channel) {
        List<TradeOrderRow> subs = physical(p.parentOrderNo);
        // 先比版本：客户端看到的是旧地址时直接要求刷新
        if (!subs.isEmpty()
                && subs.getFirst().addressVersion != null
                && subs.getFirst().addressVersion != expectedVersion) {
            throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        Plan plan = plan(p, neu);
        if (!plan.modifiable()) {
            throw rejection(plan);
        }
        if (plan.addressVersion() != expectedVersion) {
            throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        Instant now = clock.instant();
        TradeOrderRow first = subs.getFirst();
        policy.check(OrderActionCodes.MODIFY_ADDRESS, views.context(first, p, true), viewer, now);
        ReceiverSnapshot old = TradeJson.read(first.receiverSnapshot, ReceiverSnapshot.class);
        boolean crossState = old == null || !Objects.equals(old.state(), neu.state());
        RiskApi.RiskAssessment assessment =
                assess(p, neu, requestId, viewer, operatorId, ip, deviceId, crossState, challengeToken);
        boolean riskHold =
                assessment.reasonCodes() != null && assessment.reasonCodes().contains("MANUAL_REVIEW");
        String changeNo = "AC" + ids.nextId();
        int toVersion = expectedVersion + 1;
        List<TradeOrderRow> updated = new ArrayList<>();
        for (TradeOrderRow o : subs) {
            FulfillmentApi.UpdateReceiverResult r = fulfillment.updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                    changeNo, o.orderNo, FulfillmentFacade.address(neu), expectedVersion, toVersion, riskHold));
            if (r == null || !r.success()) {
                rollback(changeNo, updated, old, toVersion, expectedVersion);
                throw failure(r == null ? null : r.failReason());
            }
            updated.add(o);
        }
        AddressChangeRow row;
        try {
            row = tx.execute(s -> persist(
                    p,
                    subs,
                    old,
                    neu,
                    plan,
                    requestId,
                    changeNo,
                    expectedVersion,
                    toVersion,
                    assessment,
                    viewer,
                    operatorId,
                    reason,
                    channel,
                    crossState));
        } catch (RuntimeException e) {
            rollback(changeNo, updated, old, toVersion, expectedVersion);
            throw e;
        }
        String refundNo = null;
        if (row.refundAmount.signum() > 0) {
            refundNo = requestRefund(row, first.payNo == null ? p.payNo : first.payNo);
        }
        return new BuyerOrderApi.AddressChangeResult(changeNo, toVersion, Money.usd(row.refundAmount), refundNo);
    }

    private AddressChangeRow persist(
            ParentOrderRow p,
            List<TradeOrderRow> subs,
            ReceiverSnapshot old,
            ReceiverSnapshot neu,
            Plan plan,
            String requestId,
            String changeNo,
            int fromVersion,
            int toVersion,
            RiskApi.RiskAssessment assessment,
            Viewer viewer,
            long operatorId,
            String reason,
            String channel,
            boolean crossState) {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int count = p.addressChangeCount == null ? 0 : p.addressChangeCount;
        if (progress.bumpAddressChangeCount(p.parentOrderNo, count, now) == 0) {
            throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        String json = TradeJson.write(neu);
        for (TradeOrderRow o : subs) {
            LocalDate[] promise = plan.newPromises().getOrDefault(o.orderNo, new LocalDate[] {null, null});
            if (progress.changeReceiver(o.orderNo, json, fromVersion, toVersion, promise[0], promise[1], now) == 0) {
                throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
            }
            orders.log(
                    o.orderNo,
                    o.status,
                    o.status,
                    "MODIFY_ADDRESS",
                    viewer == Viewer.OPS ? "OPS" : "BUYER",
                    operatorId,
                    changeNo,
                    now);
        }
        AddressChangeRow row = new AddressChangeRow();
        row.id = ids.nextId();
        row.changeNo = changeNo;
        row.parentOrderNo = p.parentOrderNo;
        row.requestId = requestId;
        row.fromVersion = fromVersion;
        row.toVersion = toVersion;
        row.oldReceiverEnc = cipher.encrypt(TradeJson.write(old).getBytes(StandardCharsets.UTF_8));
        row.newReceiverEnc = cipher.encrypt(json.getBytes(StandardCharsets.UTF_8));
        row.oldState = old == null || old.state() == null ? "" : old.state();
        row.newState = neu.state();
        row.feeDiffs = TradeJson.write(plan.entries());
        row.refundAmount = plan.refund();
        row.refundStatus = plan.refund().signum() > 0 ? "PROCESSING" : "NONE";
        row.riskVerdict = assessment.verdict().name();
        row.riskReasons = TradeJson.write(assessment.reasonCodes() == null ? List.of() : assessment.reasonCodes());
        row.operatorType = viewer == Viewer.OPS ? "OPS" : "BUYER";
        row.operatorId = operatorId;
        row.channel = channel;
        row.reason = reason;
        row.currency = "USD";
        row.createdAt = now;
        row.updatedAt = now;
        changes.insert(row);
        events.publishEvent(new OrderAddressChanged(
                UUID.randomUUID().toString(),
                p.parentOrderNo,
                clock.instant(),
                changeNo,
                p.userId,
                subs.stream().map(o -> o.orderNo).toList(),
                toVersion,
                neu.state(),
                neu.zip().length() < 3 ? neu.zip() : neu.zip().substring(0, 3),
                crossState,
                plan.entries().stream()
                        .map(e ->
                                new OrderFeeDiffBrief(e.orderNo(), Money.usd(e.freightDiff()), Money.usd(e.taxDiff())))
                        .toList(),
                Money.usd(plan.refund()),
                row.operatorType));
        if (viewer == Viewer.OPS) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("changeNo", changeNo);
            detail.put("fromVersion", fromVersion);
            detail.put("toVersion", toVersion);
            detail.put("newState", neu.state());
            detail.put("refund", plan.refund().toPlainString());
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operatorId,
                    subs.getFirst().sellerId,
                    "trade.order.change_address",
                    "PARENT_ORDER",
                    p.parentOrderNo,
                    detail,
                    reason,
                    null));
        }
        return row;
    }

    /** 差额退款（幂等键 ADDRESS_CHANGE + 变更单号）；失败不影响改地址结果，由 OrderAddressChanged 监听兜底重试。 */
    public String requestRefund(AddressChangeRow row, String payNo) {
        try {
            PaymentApi.RefundView v = payment.refund(new PaymentApi.RefundRequestCommand(
                    RefundBizType.ADDRESS_CHANGE,
                    row.changeNo,
                    payNo,
                    null,
                    Money.usd(row.refundAmount),
                    "ADDRESS_CHANGE"));
            changes.markRefund(
                    row.changeNo, v.refundNo(), "PROCESSING", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            return v.refundNo();
        } catch (RuntimeException e) {
            log.warn("address change refund request failed, will retry: change={}", row.changeNo, e);
            return null;
        }
    }

    private RiskApi.RiskAssessment assess(
            ParentOrderRow p,
            ReceiverSnapshot neu,
            String requestId,
            Viewer viewer,
            long operatorId,
            String ip,
            String deviceId,
            boolean crossState,
            String challengeToken) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("crossState", String.valueOf(crossState));
        attrs.put("changeCount", String.valueOf(p.addressChangeCount == null ? 0 : p.addressChangeCount));
        attrs.put("newState", neu.state());
        RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                riskRequestId(requestId),
                RiskApi.RiskScene.ORDER_ADDRESS_CHANGE,
                viewer == Viewer.OPS ? "OPS" : "BUYER",
                String.valueOf(viewer == Viewer.OPS ? operatorId : p.userId),
                null,
                null,
                ip,
                deviceId,
                p.parentOrderNo,
                attrs));
        if (a.verdict() == RiskApi.RiskVerdict.BLOCK) {
            throw new BizException(UserError.RISK_BLOCKED);
        }
        if (a.verdict() == RiskApi.RiskVerdict.CHALLENGE
                && (challengeToken == null || !risk.verifyChallenge(riskRequestId(requestId), challengeToken, ip))) {
            throw new BizException(UserError.RISK_CHALLENGE_REQUIRED);
        }
        return a;
    }

    private void rollback(
            String changeNo, List<TradeOrderRow> updated, ReceiverSnapshot old, int currentVersion, int oldVersion) {
        for (TradeOrderRow o : updated) {
            try {
                fulfillment.updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                        changeNo + "-RB",
                        o.orderNo,
                        FulfillmentFacade.address(old),
                        currentVersion,
                        oldVersion,
                        false));
            } catch (RuntimeException e) {
                log.error(
                        "address change rollback on delivery failed, manual handling required: change={}, order={}",
                        changeNo,
                        o.orderNo,
                        e);
            }
        }
    }

    private BuyerOrderApi.AddressChangeResult replay(String requestId, String parentOrderNo) {
        AddressChangeRow r = changes.selectOne(new QueryWrapper<AddressChangeRow>().eq("request_id", requestId));
        if (r == null) {
            return null;
        }
        if (!parentOrderNo.equals(r.parentOrderNo)) {
            throw new BizException(TradeError.TRADE_ACTION_NOT_ALLOWED, "The request id was already used.");
        }
        return new BuyerOrderApi.AddressChangeResult(r.changeNo, r.toVersion, Money.usd(r.refundAmount), r.refundNo);
    }

    /** 幂等键落库（request_id ≤ 80）：过长的客户端键取 SHA-256。 */
    static String requestKey(String raw) {
        if (raw.length() <= 80) {
            return raw;
        }
        return "H:" + sha256(raw);
    }

    /** 风控 requestId（≤ 64）：按幂等键确定性生成，同一请求重试不重复计频。 */
    static String riskRequestId(String requestId) {
        return "addr:" + UUID.nameUUIDFromBytes(requestId.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(String s) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                            .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static BizException rejection(Plan plan) {
        return switch (plan.reasonCode()) {
            case "LIMIT_REACHED" -> new BizException(TradeError.TRADE_ADDRESS_CHANGE_LIMIT);
            case "FEE_INCREASED" ->
                new BizException(
                        TradeError.TRADE_ADDRESS_FEE_INCREASED,
                        TradeError.TRADE_ADDRESS_FEE_INCREASED.defaultMessage(),
                        plan.details());
            case "UNDELIVERABLE" -> new BizException(TradeError.TRADE_ADDRESS_UNDELIVERABLE);
            case "OUTBOUND" -> new BizException(TradeError.TRADE_ADDRESS_LOCKED);
            case "DISPUTE_HOLD" -> new BizException(TradeError.TRADE_DISPUTE_HOLD);
            default ->
                new BizException(
                        TradeError.TRADE_ACTION_NOT_ALLOWED, "The shipping address can't be changed for this order.");
        };
    }

    static BizException failure(String reason) {
        if ("VERSION_MISMATCH".equals(reason)) {
            return new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        if ("UNDELIVERABLE".equals(reason)) {
            return new BizException(TradeError.TRADE_ADDRESS_UNDELIVERABLE);
        }
        return new BizException(TradeError.TRADE_ADDRESS_LOCKED);
    }

    private List<TradeOrderRow> physical(String parentOrderNo) {
        return orders.ordersOf(parentOrderNo).stream()
                .filter(o -> "PHYSICAL".equals(o.fulfillmentType)
                        && !OrderStatus.CLOSED.name().equals(o.status))
                .toList();
    }

    private ParentOrderRow ownedParent(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return p;
    }

    /** 运营只录入地址：邮箱（账号邮箱）与未填写的电话、收件人沿用当前收货快照，不能因代改丢失。 */
    private ReceiverSnapshot withCurrentContact(ParentOrderRow p, ReceiverSnapshot r) {
        if (r == null) {
            return null;
        }
        List<TradeOrderRow> subs = physical(p.parentOrderNo);
        ReceiverSnapshot cur =
                subs.isEmpty() ? null : TradeJson.read(subs.getFirst().receiverSnapshot, ReceiverSnapshot.class);
        if (cur == null) {
            return r;
        }
        return new ReceiverSnapshot(
                blank(r.name()) ? cur.name() : r.name(),
                blank(r.phone()) ? cur.phone() : r.phone(),
                blank(r.email()) ? cur.email() : r.email(),
                r.line1(),
                r.line2(),
                r.city(),
                r.state(),
                r.zip(),
                r.country(),
                r.verified(),
                r.poBox(),
                r.military(),
                r.residential(),
                r.normalizedHash());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** 运营录入的地址：经履约地址校验补全分类（PO Box / APO / FPO / 住宅）。 */
    private ReceiverSnapshot verified(ReceiverSnapshot r) {
        if (r == null) {
            throw new BizException(TradeError.TRADE_ADDRESS_UNDELIVERABLE);
        }
        FulfillmentApi.AddressCheckView check = fulfillment.verifyAddress(FulfillmentFacade.address(r));
        boolean poBox = r.poBox() || check != null && check.poBox();
        boolean military = r.military() || check != null && check.military();
        return new ReceiverSnapshot(
                r.name(),
                r.phone(),
                r.email(),
                r.line1(),
                r.line2(),
                r.city(),
                r.state(),
                r.zip(),
                r.country() == null ? "US" : r.country(),
                check != null && check.deliverable(),
                poBox,
                military,
                check == null ? r.residential() : check.residential(),
                r.normalizedHash());
    }

    static TaxProvider.TaxAddress taxAddress(ReceiverSnapshot r) {
        return new TaxProvider.TaxAddress(
                r.line1(), r.line2(), r.city(), r.state(), r.zip(), r.country() == null ? "US" : r.country());
    }

    public static List<FeeEntry> feeEntries(String json) {
        List<FeeEntry> v = TradeJson.read(json, new TypeReference<List<FeeEntry>>() {});
        return v == null ? List.of() : v;
    }

    public AddressChangeRow find(String changeNo) {
        return changes.selectOne(new QueryWrapper<AddressChangeRow>().eq("change_no", changeNo));
    }

    /** 收件地址转换（与建履约单同口径）。 */
    static final class FulfillmentFacade {
        private FulfillmentFacade() {}

        static FulfillmentApi.PostalAddressDto address(ReceiverSnapshot r) {
            return r == null
                    ? null
                    : new FulfillmentApi.PostalAddressDto(
                            r.name(), null, r.line1(), r.line2(), r.city(), r.state(), r.zip(), r.country(), r.phone());
        }
    }
}
