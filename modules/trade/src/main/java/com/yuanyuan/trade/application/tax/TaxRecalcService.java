package com.yuanyuan.trade.application.tax;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TaxRecalcQueryApi;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 税务补算（决定 #2；交易“TaxProvider SPI”与“价格与金额一致性”TAX 行：降级估算打标 tax_estimated，事后补算，差额由平台承担，申报按引擎结果）。
 *
 * <ul>
 *   <li>登记：交易监听自身 OrderPaid，tax_estimated 的子单写一行 PENDING（{@link #enroll}）
 *   <li>补算（任务 trade.tax-recalc 每小时，{@link #runOnce}）：按父单把全部子单按下单时的分组口径重新 quote（SUBMIT；行键 = 订单行 line_key，
 *       发货地 = 库存分配的发货仓，运费 = 子单运费扣运费优惠，州规定费用按父单只算一次）。任一待补算子单仍是估算 → 引擎不可用，留在 PENDING 下一轮再试；
 *       否则记录重算税额与差异（QUOTED），再用该计算 ID 提交税务交易（COMMITTED），提交失败下一轮按同一计算 ID 重试（渠道按计算 ID 幂等）
 *   <li>不改订单金额、金额明细与账本；差异供对账（管理后台 settlement:read）
 * </ul>
 */
@Service
public class TaxRecalcService implements TaxRecalcQueryApi {

    private static final Logger log = LoggerFactory.getLogger(TaxRecalcService.class);
    /** 行级优惠组件（与 pricing-core 的计税基数口径一致：满减、券、赠品冲减、单品直降）。 */
    static final Set<String> LINE_DISCOUNTS = Set.of("ORDER_PROMO", "COUPON", "GIFT_PROMO", "ITEM_PROMO");
    /** Stripe Tax 计算 90 天内可提交；超过 80 天仍未提交的重新计算。 */
    static final Duration REQUOTE_AFTER = Duration.ofDays(80);

    private final TaxRecalcMapper rows;
    private final OrderLines orders;
    private final TaxProvider tax;
    private final StockApi stock;
    private final IdGenerator ids;
    private final Clock clock;
    private final PendingTaxReversals reversals;

    TaxRecalcService(
            TaxRecalcMapper rows,
            OrderLines orders,
            TaxProvider tax,
            StockApi stock,
            IdGenerator ids,
            Clock clock,
            PendingTaxReversals reversals) {
        this.rows = rows;
        this.orders = orders;
        this.tax = tax;
        this.stock = stock;
        this.ids = ids;
        this.clock = clock;
        this.reversals = reversals;
    }

    /** 本轮结果：重算（含提交）的子单数、仍待引擎的子单数、提交成功的子单数。 */
    public record RunResult(int quoted, int pending, int committed) {}

    /** 登记一张降级估算的已付子单（幂等）。 */
    public void enroll(String orderNo) {
        TradeOrderRow o = orders.order(orderNo);
        if (o == null || !Boolean.TRUE.equals(o.taxEstimated)) {
            return;
        }
        LocalDateTime now = now();
        TaxRecalcRow r = new TaxRecalcRow();
        r.id = ids.nextId();
        r.orderNo = o.orderNo;
        r.parentOrderNo = o.parentOrderNo;
        ReceiverSnapshot to = TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
        r.shipToState = to == null ? null : to.state();
        r.currency = o.currency;
        r.estimatedTax = nz(o.taxAmount);
        r.estimatedFee = nz(o.regulatoryFeeAmount);
        r.paidAt = o.paidAt;
        r.createdAt = now;
        r.updatedAt = now;
        rows.enroll(r);
    }

    /** 一轮补算：处理全部有待补算子单的父单（游标翻页，单个父单失败不影响其他）。 */
    public RunResult runOnce() {
        int quoted = 0;
        int pending = 0;
        int committed = 0;
        String after = "";
        while (true) {
            List<String> parents = rows.pendingParents(after, 100);
            if (parents.isEmpty()) {
                break;
            }
            for (String parent : parents) {
                JobRound.item();
                try {
                    RunResult r = recalcParent(parent);
                    quoted += r.quoted();
                    pending += r.pending();
                    committed += r.committed();
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn("tax recalc failed, will retry next round: parent={}", parent, e);
                }
            }
            after = parents.getLast();
        }
        // 收尾：上一轮补发失败的、与提交并发登记而漏掉的待办冲回
        try {
            reversals.flushCommitted();
        } catch (RuntimeException e) {
            log.warn("deferred tax reverse sweep failed, will retry next round", e);
        }
        return new RunResult(quoted, pending, committed);
    }

    RunResult recalcParent(String parentOrderNo) {
        List<TaxRecalcRow> mine = rows.selectList(new QueryWrapper<TaxRecalcRow>()
                .eq("parent_order_no", parentOrderNo)
                .in("status", List.of("PENDING", "QUOTED")));
        int quoted = 0;
        LocalDateTime now = now();
        requeueExpired(mine, now);
        List<TaxRecalcRow> toQuote =
                mine.stream().filter(r -> "PENDING".equals(r.status)).toList();
        if (!toQuote.isEmpty()) {
            TaxProvider.TaxQuote q = tax.quote(request(parentOrderNo));
            for (TaxRecalcRow r : toQuote) {
                TaxProvider.GroupTax g = q.groups().stream()
                        .filter(x -> r.orderNo.equals(x.groupKey()))
                        .findFirst()
                        .orElse(null);
                if (g == null
                        || g.estimated()
                        || g.calculationId() == null
                        || g.calculationId().isBlank()) {
                    rows.markAttemptFailed(r.id, r.version, "ENGINE_UNAVAILABLE", now);
                    continue;
                }
                BigDecimal engineTax = GroupTaxes.tax(g);
                BigDecimal engineFee = GroupTaxes.fee(g);
                BigDecimal diff = engineTax.add(engineFee).subtract(r.estimatedTax.add(r.estimatedFee));
                if (rows.markQuoted(r.id, r.version, engineTax, engineFee, diff, g.calculationId(), now) == 1) {
                    quoted++;
                    r.status = "QUOTED";
                    r.version = r.version + 1;
                    r.calculationId = g.calculationId();
                    if (diff.signum() != 0) {
                        log.info(
                                "tax recalculated with difference: order={}, state={}, estimated={}, engine={}, diff={}",
                                r.orderNo,
                                r.shipToState,
                                r.estimatedTax.add(r.estimatedFee),
                                engineTax.add(engineFee),
                                diff);
                    }
                }
            }
        }
        int pending =
                (int) mine.stream().filter(r -> "PENDING".equals(r.status)).count();
        int committed = commitQuoted(mine, now);
        return new RunResult(quoted, pending, committed);
    }

    /** 已重算但超过 REQUOTE_AFTER 仍未提交的计算（引擎计算有有效期）退回 PENDING 重新计算。 */
    private void requeueExpired(List<TaxRecalcRow> mine, LocalDateTime now) {
        for (TaxRecalcRow r : mine) {
            if ("QUOTED".equals(r.status)
                    && r.quotedAt != null
                    && r.quotedAt.plus(REQUOTE_AFTER).isBefore(now)
                    && rows.requeue(r.id, r.version, now) == 1) {
                r.status = "PENDING";
                r.version = r.version + 1;
                r.calculationId = null;
            }
        }
    }

    /** 提交已重算（QUOTED）的计算；外部调用不在事务内，失败记录原因留待下一轮重试。返回提交成功数。 */
    private int commitQuoted(List<TaxRecalcRow> mine, LocalDateTime now) {
        int committed = 0;
        for (TaxRecalcRow r : mine) {
            if (!"QUOTED".equals(r.status)) {
                continue;
            }
            try {
                tax.commit(r.calculationId, r.orderNo);
                if (rows.markCommitted(r.id, r.version, now) == 1) {
                    committed++;
                    // 补算提交前发生的退款 / 拒付冲回此时才有税务交易可冲：补发（变更 iteration-5 #1028）
                    reversals.flush(r.orderNo);
                }
            } catch (RuntimeException e) {
                log.warn("tax commit after recalc failed, will retry: order={}", r.orderNo, e);
                rows.markCommitFailed(r.id, r.version, truncate(e.getMessage()), now);
            }
        }
        return committed;
    }

    /** 按父单重建计税请求：全部子单（含已提交的），分组键 = 子单号，顺序与下单时一致（子单按 id 升序）。 */
    TaxProvider.TaxRequest request(String parentOrderNo) {
        return request(parentOrderNo, null, Map.of(), "SUBMIT", null);
    }

    /**
     * 按父单重建计税请求（改地址试算也用：迭代 3 切片 4）。
     *
     * @param shipTo 收货地址；为空取子单收货快照
     * @param freightOverride 子单号 → 计税运费（运费扣运费优惠）；未给的按金额明细
     * @param onlyOrders 只包含这些子单（为空 = 全部子单）
     */
    public TaxProvider.TaxRequest request(
            String parentOrderNo,
            TaxProvider.TaxAddress shipTo,
            Map<String, Money> freightOverride,
            String mode,
            Set<String> onlyOrders) {
        List<TradeOrderRow> subs = orders.ordersOf(parentOrderNo).stream()
                .filter(o -> onlyOrders == null || onlyOrders.contains(o.orderNo))
                .toList();
        TaxProvider.TaxAddress to = shipTo;
        String currency = SiteContext.currencyCode();
        List<TaxProvider.TaxGroup> groups = new ArrayList<>();
        for (TradeOrderRow o : subs) {
            currency = o.currency == null ? currency : o.currency;
            Currency cur = Currency.getInstance(currency);
            if (to == null) {
                ReceiverSnapshot r = TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
                if (r != null) {
                    to = new TaxProvider.TaxAddress(
                            r.line1(),
                            r.line2(),
                            r.city(),
                            r.state(),
                            r.zip(),
                            r.country() == null ? "US" : r.country());
                }
            }
            List<AmountDetailRow> details = orders.detailsOf(o.orderNo);
            List<TaxProvider.TaxLine> lines = new ArrayList<>();
            for (OrderItemRow item : orders.itemsOf(o.orderNo)) {
                BigDecimal gross = BigDecimal.ZERO;
                BigDecimal discount = BigDecimal.ZERO;
                for (AmountDetailRow d : details) {
                    if (!item.itemId.equals(d.itemId)) {
                        continue;
                    }
                    if ("ITEM_PRICE".equals(d.type)) {
                        gross = gross.add(d.amount);
                    } else if (LINE_DISCOUNTS.contains(d.type)) {
                        discount = discount.subtract(d.amount);
                    }
                }
                lines.add(new TaxProvider.TaxLine(
                        item.lineKey,
                        new Quantity(item.quantity),
                        Money.of(gross, cur),
                        Money.of(discount, cur),
                        item.taxCode));
            }
            BigDecimal freight = BigDecimal.ZERO;
            for (AmountDetailRow d : details) {
                if (d.itemId == null && ("FREIGHT".equals(d.type) || "SHIPPING_PROMO".equals(d.type))) {
                    freight = freight.add(d.amount);
                }
            }
            Money freightBase = freightOverride.containsKey(o.orderNo)
                    ? freightOverride.get(o.orderNo)
                    : Money.of(freight.max(BigDecimal.ZERO), cur);
            groups.add(new TaxProvider.TaxGroup(o.orderNo, shipFrom(o), lines, freightBase));
        }
        return new TaxProvider.TaxRequest(mode, currency, to, groups);
    }

    private TaxProvider.TaxAddress shipFrom(TradeOrderRow o) {
        if (o.warehouseId == null) {
            return null;
        }
        for (StockApi.AllocationView a : stock.getAllocations(o.orderNo)) {
            if (a.warehouse() != null && a.warehouse().postalCode() != null) {
                return new TaxProvider.TaxAddress(
                        null, null, null, a.warehouse().state(), a.warehouse().postalCode(), "US");
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 查询（管理后台）

    @Override
    public PageResult<TaxRecalcView> list(TaxRecalcQuery query) {
        long total = rows.selectCount(where(query));
        List<TaxRecalcRow> page = rows.selectList(where(query)
                .orderByDesc("paid_at")
                .orderByDesc("id")
                .last("LIMIT " + query.page().size() + " OFFSET " + query.page().offset()));
        return PageResult.of(page.stream().map(TaxRecalcService::view).toList(), total, query.page());
    }

    @Override
    public TaxRecalcSummary summary(TaxRecalcQuery query) {
        long count = 0;
        long pending = 0;
        long recalculated = 0;
        BigDecimal estimated = BigDecimal.ZERO;
        BigDecimal engine = BigDecimal.ZERO;
        BigDecimal diff = BigDecimal.ZERO;
        for (Map<String, Object> m : rows.selectMaps(where(query)
                .select(
                        "status",
                        "COUNT(*) AS n",
                        "COALESCE(SUM(estimated_tax + estimated_fee), 0) AS est",
                        "COALESCE(SUM(engine_tax + engine_fee), 0) AS eng",
                        "COALESCE(SUM(diff_amount), 0) AS diff")
                .groupBy("status"))) {
            String status = String.valueOf(get(m, "status"));
            long n = ((Number) get(m, "n")).longValue();
            count += n;
            if ("PENDING".equals(status)) {
                pending += n;
                continue;
            }
            recalculated += n;
            estimated = estimated.add(dec(get(m, "est")));
            engine = engine.add(dec(get(m, "eng")));
            diff = diff.add(dec(get(m, "diff")));
        }
        return new TaxRecalcSummary(
                count,
                pending,
                recalculated,
                Money.of(estimated, SiteContext.currency()),
                Money.of(engine, SiteContext.currency()),
                Money.of(diff, SiteContext.currency()));
    }

    private static QueryWrapper<TaxRecalcRow> where(TaxRecalcQuery q) {
        QueryWrapper<TaxRecalcRow> w = new QueryWrapper<>();
        if (q.status() != null && !q.status().isBlank()) {
            w.eq("status", q.status());
        }
        if (q.orderNo() != null && !q.orderNo().isBlank()) {
            w.and(x -> x.eq("order_no", q.orderNo()).or().eq("parent_order_no", q.orderNo()));
        }
        if (q.state() != null && !q.state().isBlank()) {
            w.eq("ship_to_state", q.state());
        }
        if (q.paidFrom() != null) {
            w.ge("paid_at", LocalDateTime.ofInstant(q.paidFrom(), ZoneOffset.UTC));
        }
        if (q.paidTo() != null) {
            w.lt("paid_at", LocalDateTime.ofInstant(q.paidTo(), ZoneOffset.UTC));
        }
        return w;
    }

    static TaxRecalcView view(TaxRecalcRow r) {
        Currency cur = Currency.getInstance(r.currency == null ? SiteContext.currencyCode() : r.currency);
        return new TaxRecalcView(
                r.orderNo,
                r.parentOrderNo,
                r.shipToState,
                r.status,
                money(r.estimatedTax, cur),
                money(r.estimatedFee, cur),
                money(r.engineTax, cur),
                money(r.engineFee, cur),
                money(r.diffAmount, cur),
                r.calculationId,
                r.attempts == null ? 0 : r.attempts,
                r.lastError,
                instant(r.paidAt),
                instant(r.quotedAt),
                instant(r.committedAt));
    }

    /** MySQL 驱动返回的列名大小写不定（别名按原样，status 可能大写）。 */
    private static Object get(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v != null ? v : m.get(key.toUpperCase());
    }

    private static BigDecimal dec(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    private static Money money(BigDecimal v, Currency cur) {
        return v == null ? null : Money.of(v, cur);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String truncate(String s) {
        if (s == null) {
            return "COMMIT_FAILED";
        }
        return s.length() > 250 ? s.substring(0, 250) : s;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
