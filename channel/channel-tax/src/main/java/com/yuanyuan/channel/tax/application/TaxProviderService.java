package com.yuanyuan.channel.tax.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.channel.tax.domain.FallbackRates;
import com.yuanyuan.channel.tax.domain.RegulatoryFees;
import com.yuanyuan.channel.tax.infrastructure.TaxReversalMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxReversalRow;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * {@link TaxProvider} 实现：选择税务引擎或降级估算，并负责提交 / 冲回的幂等落库。税务交易表、冷却期、州规定费用都留在平台这一层；
 * 引擎经 {@link TaxEngine}（{@link SpiTaxEngine} 经运行时调用接入包 {@code tax-stripe}，平台 SPI 计划 M4），降级经 {@link FallbackTaxEngineProvider}
 * （备用税率表，平台默认实现，进程内直接调用）。
 *
 * <ul>
 *   <li>选择：配置了引擎密钥且功能开关 {@value #STRIPE_FLAG} 打开时按分组调引擎；超时 / 不可用 / 熔断打开 / 包被停用 / 响应异常时该分组降级为
 *       州基础税率估算（estimated = true，无 calculationId）。降级被关闭（运行参数 tax.fallback.enabled = false）时抛
 *       CHANNEL_TAX_UNAVAILABLE；地址无法定位税区抛 CHANNEL_TAX_ADDRESS_INVALID。</li>
 *   <li>冷却（UAT E32，变更 iteration-5 #751）：计价时 Stripe Tax 不可用（超时、5xx、熔断打开）后，{@link TaxSettings#stripeCooldown()}
 *       内（默认 60 秒）的计价不再调用、直接按上一条降级（同一次计价的后续分组也直接降级），结算页不再每次等超时。只作用于计价；
 *       提交与冲回照常调用，失败由事件发布登记重试。状态在进程内，web 与 worker 各自判断。</li>
 *   <li>州规定费用：两条路径都按规则表计算（{@link RegulatoryFees}）。</li>
 *   <li>commit / reverse 不降级：失败抛异常，由交易的事件发布登记重试；外部调用不包在数据库事务内。</li>
 * </ul>
 */
@Service
public class TaxProviderService implements TaxProvider {

    private static final Logger log = LoggerFactory.getLogger(TaxProviderService.class);

    /** 功能开关：是否调用 Stripe Tax（不存在视为关闭 → 只用降级估算）。 */
    public static final String STRIPE_FLAG = "tax.stripe";

    static final String PROVIDER_STRIPE = "STRIPE_TAX";
    static final String PROVIDER_FALLBACK = "FALLBACK";
    static final String PROVIDER_MIXED = "MIXED";
    /** 价内含税（中国站 cn-#37）。 */
    static final String PROVIDER_CN_INCLUSIVE = "CN_INCLUSIVE";

    static final String SHIPPING_PREFIX = "SHIPPING:";
    /** tax_transaction.status：已提交为税务交易（PENDING → COMMITTED → REVERSED）。 */
    private static final String COMMITTED = "COMMITTED";
    /** tax_reversal.status：冲回已完成（PENDING → COMPLETED）。 */
    private static final String COMPLETED = "COMPLETED";

    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final Optional<TaxEngine> stripe;
    private final FallbackTaxEngineProvider fallback;
    private final TaxSettings settings;
    private final FeatureFlags flags;
    private final TaxTransactionMapper transactions;
    private final TaxReversalMapper reversals;
    private final IdGenerator ids;
    private final JsonMapper json;
    private final Clock clock;
    private MeterRegistry meters;
    /** 站点价内含税（{@code shop.site.tax-inclusive}，中国站 profile {@code cn} 打开；cn-#37）。 */
    private boolean inclusive;
    /** 计价冷却截止（epoch 毫秒）：在此之前不调用 Stripe Tax 计价。 */
    private volatile long stripeCoolingUntil;
    /** 冲回记录单独提交（REQUIRES_NEW）：Stripe 已冲回后外层事务回滚也不丢本地记录（变更 iteration-4 #47 修订）；没有事务管理器（单测）时直接执行。 */
    private TransactionTemplate ownTx;

    public TaxProviderService(
            Optional<TaxEngine> stripe,
            TaxSettings settings,
            FeatureFlags flags,
            TaxTransactionMapper transactions,
            TaxReversalMapper reversals,
            IdGenerator ids,
            JsonMapper json,
            Clock clock) {
        this.stripe = stripe;
        this.fallback = new FallbackTaxEngineProvider(settings);
        this.settings = settings;
        this.flags = flags;
        this.transactions = transactions;
        this.reversals = reversals;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    /** 税务降级指标 shop_tax_fallback_total（告警“税务降级启用”P2，迭代 4 设计变更 #62）；没有指标注册表时不计数。 */
    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry meters) {
        this.meters = meters;
    }

    @Autowired(required = false)
    void setTransactionManager(PlatformTransactionManager tm) {
        TransactionTemplate t = new TransactionTemplate(tm);
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.ownTx = t;
    }

    private void inOwnTx(Runnable work) {
        inOwnTx(() -> {
            work.run();
            return null;
        });
    }

    /** 外层事务（可重复读）看不到内层提交的行，需要的行在内层读出返回。 */
    private <T> T inOwnTx(java.util.function.Supplier<T> work) {
        return ownTx == null ? work.get() : ownTx.execute(s -> work.get());
    }

    /** 站点是否价内含税：打开后计价只走 {@link CnInclusiveTaxEngineProvider}，不调 Stripe Tax、不按备用税率估算、不算州规定费用。 */
    @Autowired
    void setInclusive(@Value("${shop.site.tax-inclusive:false}") boolean inclusive) {
        this.inclusive = inclusive;
    }

    @Override
    public TaxQuote quote(TaxRequest request) {
        if (inclusive) {
            return inclusiveQuote(request);
        }
        if (request.shipTo() == null
                || request.shipTo().state() == null
                || request.shipTo().state().isBlank()) {
            throw new BizException(
                    TaxError.CHANNEL_TAX_ADDRESS_INVALID, TaxError.CHANNEL_TAX_ADDRESS_INVALID.defaultMessage());
        }
        FallbackRates rates = fallback.rates();
        boolean useStripe = stripe.isPresent() && flags.isOn(STRIPE_FLAG);
        boolean anyEstimated = false;
        boolean anyStripe = false;
        List<GroupTax> computed = new ArrayList<>(request.groups().size());
        for (TaxGroup g : request.groups()) {
            GroupTax gt = useStripe ? stripeQuote(request, g) : null;
            if (gt == null) {
                if (!settings.fallbackEnabled()) {
                    throw new BizException(
                            TaxError.CHANNEL_TAX_UNAVAILABLE, TaxError.CHANNEL_TAX_UNAVAILABLE.defaultMessage());
                }
                gt = fallback.calculate(request.shipTo(), g, rates);
                anyEstimated = true;
                if (meters != null) {
                    meters.counter("shop_tax_fallback", "stripe_enabled", String.valueOf(useStripe))
                            .increment();
                }
                log.info(
                        "tax estimated by fallback rates: group={}, state={}",
                        g.groupKey(),
                        request.shipTo().state());
            } else {
                anyStripe = true;
            }
            computed.add(gt);
        }
        Map<String, Map<String, Money>> fees = RegulatoryFees.compute(
                request, settings.feeRules(), rates, LocalDate.now(clock.withZone(BUSINESS_ZONE)));
        List<GroupTax> groups = new ArrayList<>(computed.size());
        for (GroupTax gt : computed) {
            groups.add(new GroupTax(
                    gt.groupKey(),
                    gt.calculationId(),
                    gt.taxByLine(),
                    gt.freightTax(),
                    Map.copyOf(fees.getOrDefault(gt.groupKey(), Map.of())),
                    gt.estimated(),
                    gt.expiresAt()));
        }
        String provider = !anyEstimated ? PROVIDER_STRIPE : anyStripe ? PROVIDER_MIXED : PROVIDER_FALLBACK;
        return new TaxQuote(List.copyOf(groups), anyEstimated, provider);
    }

    private TaxQuote inclusiveQuote(TaxRequest request) {
        java.util.Currency currency = java.util.Currency.getInstance(request.currency());
        com.yuanyuan.common.config.InclusiveTaxRates rates = settings.inclusiveRates();
        List<GroupTax> groups = new ArrayList<>(request.groups().size());
        for (TaxGroup g : request.groups()) {
            groups.add(CnInclusiveTaxEngineProvider.calculate(g, currency, rates));
        }
        return new TaxQuote(List.copyOf(groups), false, PROVIDER_CN_INCLUSIVE);
    }

    private GroupTax stripeQuote(TaxRequest request, TaxGroup g) {
        if (clock.millis() < stripeCoolingUntil) {
            log.info("stripe tax cooling down after a failure, fall back: group={}", g.groupKey());
            return null;
        }
        try {
            return stripe.orElseThrow().calculate(request, g);
        } catch (TaxEngineException e) {
            if (e.addressInvalid()) {
                throw new BizException(
                        TaxError.CHANNEL_TAX_ADDRESS_INVALID, TaxError.CHANNEL_TAX_ADDRESS_INVALID.defaultMessage(), e);
            }
            if (e.unavailable()) {
                if (e.outage()) {
                    stripeCoolingUntil =
                            clock.millis() + settings.stripeCooldown().toMillis();
                }
                log.warn("stripe tax unavailable, fall back: group={}, error={}", g.groupKey(), e.getMessage());
            } else {
                // 请求被拒（参数问题属于程序缺陷）：不拒单，降级并告警
                log.error("stripe tax rejected request, fall back: group={}, error={}", g.groupKey(), e.getMessage());
            }
            return null;
        }
    }

    @Override
    public void commit(String calculationId, String orderNo) {
        commit(calculationId, orderNo, orderNo);
    }

    /**
     * @param reference Stripe 税务交易 reference：首次提交为子单号；改地址重新提交为“子单号-改地址单号”。Stripe 要求 reference 在全部交易（含冲回）中唯一，
     *     重新提交沿用子单号会被拒绝（变更 iteration-4 #47 修订）
     */
    void commit(String calculationId, String orderNo, String reference) {
        if (calculationId == null || calculationId.isBlank()) {
            throw new IllegalArgumentException("calculationId is required (estimated orders are re-quoted first)");
        }
        TaxEngine client = stripe.orElseThrow(TaxProviderService::unavailable);
        // 本地记录单独提交（与 reverse 同一做法，变更 iteration-5 #846）：调用方之后的步骤失败回滚时，已在 Stripe 建好的交易不丢，
        // 否则 24 小时后幂等键过期，重放会因 reference 重复永远失败
        TaxTransactionRow row = inOwnTx(() -> {
            transactions.insertPending(
                    ids.nextId(), calculationId, orderNo, PROVIDER_STRIPE, SiteContext.currencyCode(), now());
            return transactions.selectOne(new QueryWrapper<TaxTransactionRow>().eq("calculation_id", calculationId));
        });
        if (COMMITTED.equals(row.status)) {
            if (!orderNo.equals(row.orderNo)) {
                log.warn(
                        "tax calculation already committed for another order: calculation={}, committed={}, requested={}",
                        calculationId,
                        row.orderNo,
                        orderNo);
            }
            return;
        }
        TaxEngine.Transaction txn;
        try {
            txn = client.createTransaction(calculationId, reference);
        } catch (TaxEngineException e) {
            if (e.unavailable()) {
                throw new BizException(
                        TaxError.CHANNEL_TAX_UNAVAILABLE,
                        MessageText.variant(TaxError.CHANNEL_TAX_UNAVAILABLE, "taxCommitUnavailable"),
                        e);
            }
            throw new BizException(
                    TaxError.CHANNEL_TAX_CALCULATION_EXPIRED,
                    TaxError.CHANNEL_TAX_CALCULATION_EXPIRED.defaultMessage(),
                    e);
        }
        ArrayNode lines = json.createArrayNode();
        for (TaxEngine.TransactionLine l : txn.lines()) {
            lines.addObject()
                    .put("reference", l.reference())
                    .put("lineItemId", l.lineItemId())
                    .put("amount", l.amount().toPlainString())
                    .put("amountTax", l.amountTax().toPlainString());
        }
        String linesJson = json.writeValueAsString(lines);
        int updated = inOwnTx(() -> transactions.markCommitted(
                row.id,
                row.version,
                txn.id(),
                linesJson,
                txn.shippingAmount().amount(),
                txn.shippingTax().amount(),
                now()));
        if (updated == 0) {
            log.info("tax transaction committed concurrently: calculation={}", calculationId);
        }
    }

    @Override
    public void reverse(String orderNo, String refundNo, List<TaxReverseLine> lines) {
        if (inclusive) {
            // 价内含税没有提交过税务交易、应付税为 0：无可冲回（红冲发票由发票模块处理）
            log.info("tax reverse skipped for inclusive-tax site: order={}, refund={}", orderNo, refundNo);
            return;
        }
        TaxReversalRow done = reversalOf(refundNo);
        if (done != null && COMPLETED.equals(done.status)) {
            return;
        }
        TaxTransactionRow txn = latestCommitted(orderNo);
        if (txn == null) {
            // 尚未提交（提交失败待重试，或降级估算待补算）：抛出让调用方稍后重试
            throw new BizException(
                    TaxError.CHANNEL_TAX_UNAVAILABLE,
                    MessageText.variant(TaxError.CHANNEL_TAX_UNAVAILABLE, "noCommittedTaxTransactionFor"));
        }
        TaxEngine client = stripe.orElseThrow(TaxProviderService::unavailable);
        Map<String, TaxEngine.TransactionLine> committed = committedLines(txn);
        ReversalPlan plan = plan(lines, committed);
        boolean full = isFullReversal(txn, committed, plan);

        // 先落 PENDING（refund_no 唯一，重放复用同一行），外部调用不包在数据库事务内；Stripe 以 reverse-{refundNo}-{被冲回交易} 幂等
        TaxReversalRow row = inOwnTx(() -> {
            reversals.insertPending(
                    ids.nextId(),
                    refundNo,
                    orderNo,
                    txn.id,
                    full ? "FULL" : "PARTIAL",
                    plan.totalTaxable().amount(),
                    plan.totalTax().amount(),
                    SiteContext.currencyCode(),
                    now());
            return reversalOf(refundNo);
        });
        String reversalId;
        try {
            reversalId = client.createReversal(
                    txn.providerTxnId, refundNo, full, plan.lines(committed), plan.shipAmount(), plan.shipTax());
        } catch (TaxEngineException e) {
            if (e.unavailable()) {
                throw new BizException(
                        TaxError.CHANNEL_TAX_UNAVAILABLE,
                        MessageText.variant(TaxError.CHANNEL_TAX_UNAVAILABLE, "taxReversalUnavailable"),
                        e);
            }
            throw new BizException(
                    TaxError.CHANNEL_TAX_REVERSE_INVALID, TaxError.CHANNEL_TAX_REVERSE_INVALID.defaultMessage(), e);
        }
        // 单独提交：调用方后续步骤失败回滚时，已在 Stripe 完成的冲回不丢（否则 24 小时后幂等键过期，重放因 reference 重复永远失败）
        inOwnTx(() -> reversals.markCompleted(row.id, row.version, txn.id, reversalId, now()));
    }

    /**
     * 冲回明细：商品行按 lineRef 合并（须是已提交交易里的行），运费行（lineRef = SHIPPING:{子单号}）单独累计。
     *
     * @param byRef lineRef → [应税额, 税额]
     */
    record ReversalPlan(
            Map<String, Money[]> byRef, Money shipAmount, Money shipTax, Money totalTaxable, Money totalTax) {

        List<TaxEngine.ReversalLine> lines(Map<String, TaxEngine.TransactionLine> committed) {
            List<TaxEngine.ReversalLine> out = new ArrayList<>();
            byRef.forEach((ref, amounts) ->
                    out.add(new TaxEngine.ReversalLine(committed.get(ref).lineItemId(), ref, amounts[0], amounts[1])));
            return out;
        }
    }

    private static ReversalPlan plan(List<TaxReverseLine> lines, Map<String, TaxEngine.TransactionLine> committed) {
        Map<String, Money[]> byRef = new LinkedHashMap<>();
        Money shipAmount = Money.zero(SiteContext.currency());
        Money shipTax = Money.zero(SiteContext.currency());
        Money totalTaxable = Money.zero(SiteContext.currency());
        Money totalTax = Money.zero(SiteContext.currency());
        for (TaxReverseLine l : lines) {
            if (l.taxableAmount().isNegative() || l.taxAmount().isNegative()) {
                throw invalid(MessageText.variant(TaxError.CHANNEL_TAX_REVERSE_INVALID, "amountsPositive"));
            }
            totalTaxable = totalTaxable.plus(l.taxableAmount());
            totalTax = totalTax.plus(l.taxAmount());
            if (l.lineRef().startsWith(SHIPPING_PREFIX)) {
                shipAmount = shipAmount.plus(l.taxableAmount());
                shipTax = shipTax.plus(l.taxAmount());
            } else if (!committed.containsKey(l.lineRef())) {
                throw invalid(MessageText.variant(TaxError.CHANNEL_TAX_REVERSE_INVALID, "unknownLine"));
            } else {
                byRef.merge(l.lineRef(), new Money[] {l.taxableAmount(), l.taxAmount()}, (a, b) ->
                        new Money[] {a[0].plus(b[0]), a[1].plus(b[1])});
            }
        }
        return new ReversalPlan(byRef, shipAmount, shipTax, totalTaxable, totalTax);
    }

    /**
     * 整笔冲回：这笔交易此前无已完成的冲回，且本次覆盖已提交交易的每一行与运费的全部金额（Stripe 整笔冲回不传明细）。只看这笔交易：
     * 改地址整笔冲回的是原交易，之后对重新提交的新交易整单退款仍按整笔冲回。
     */
    private boolean isFullReversal(
            TaxTransactionRow txn, Map<String, TaxEngine.TransactionLine> committed, ReversalPlan plan) {
        boolean priorReversal = reversals.selectCount(new QueryWrapper<TaxReversalRow>()
                        .eq("tax_transaction_id", txn.id)
                        .eq("status", COMPLETED))
                > 0;
        return !priorReversal
                && plan.byRef().size() == committed.size()
                && committed.values().stream().allMatch(c -> {
                    Money[] r = plan.byRef().get(c.reference());
                    return r[0].compareTo(c.amount()) == 0 && r[1].compareTo(c.amountTax()) == 0;
                })
                && plan.shipAmount().compareTo(money(txn.shippingAmount)) == 0
                && plan.shipTax().compareTo(money(txn.shippingTax)) == 0;
    }

    /** 已提交交易保存的各行（commit 时写入 line_items JSON：reference、Stripe 行号、应税额、税额），按 reference 索引。 */
    private Map<String, TaxEngine.TransactionLine> committedLines(TaxTransactionRow txn) {
        Map<String, TaxEngine.TransactionLine> committed = new LinkedHashMap<>();
        for (JsonNode n : json.readTree(txn.lineItems == null ? "[]" : txn.lineItems)) {
            String ref = n.path("reference").asString("");
            committed.put(
                    ref,
                    new TaxEngine.TransactionLine(
                            ref,
                            n.path("lineItemId").asString(""),
                            Money.of(n.path("amount").asString("0"), SiteContext.currency()),
                            Money.of(n.path("amountTax").asString("0"), SiteContext.currency())));
        }
        return committed;
    }

    private TaxReversalRow reversalOf(String reference) {
        return reversals.selectOne(new QueryWrapper<TaxReversalRow>().eq("refund_no", reference));
    }

    /**
     * 付款后改地址（变更 iteration-3 #23、#104）：按新地址重算（SUBMIT；Stripe 不可用时按州基础税率降级，返回 estimated）。
     * 子单已有已提交的税务交易且新计算来自 Stripe：整笔冲回原交易（reference = AC-changeNo，幂等）并提交新计算（reference = 子单号-changeNo）；冲回记录单独提交；新计算为降级估算时不能调整，
     * 抛 CHANNEL_TAX_UNAVAILABLE 由交易的事件发布登记重试。子单尚未提交（降级估算待补算）时只返回新税额，由补算按新地址提交。
     */
    @Override
    public TaxQuote adjust(String orderNo, String changeNo, TaxRequest newRequest) {
        TaxQuote q = quote(newRequest);
        if (inclusive) {
            return q; // 价内含税：改地址不改税额，没有税务交易要调整
        }
        String reference = "AC-" + changeNo;
        TaxReversalRow done = reversalOf(reference);
        TaxTransactionRow txn = latestCommitted(orderNo);
        if (done != null && COMPLETED.equals(done.status)) {
            // 重放：原交易已整笔冲回；补齐“标记冲回 / 提交新计算”中未完成的步骤
            TaxTransactionRow original = transactions.selectById(done.taxTransactionId);
            if (original != null && COMMITTED.equals(original.status)) {
                transactions.markReversed(original.id, now());
                txn = latestCommitted(orderNo);
            }
            if (txn == null) {
                commit(engineCalculation(q, orderNo).calculationId(), orderNo, recommitReference(orderNo, changeNo));
            }
            return q;
        }
        if (txn == null) {
            return q; // 尚未提交（降级估算待补算）：只返回新税额
        }
        GroupTax g = engineCalculation(q, orderNo);
        if (g.calculationId().equals(txn.calculationId)) {
            return q;
        }
        TaxEngine client = stripe.orElseThrow(TaxProviderService::unavailable);
        // 整笔冲回：应税额与税额为原交易各行合计 + 运费（与 reverse 记录口径一致）
        Money taxable = money(txn.shippingAmount);
        Money taxTotal = money(txn.shippingTax);
        for (TaxEngine.TransactionLine l : committedLines(txn).values()) {
            taxable = taxable.plus(l.amount());
            taxTotal = taxTotal.plus(l.amountTax());
        }
        Money taxableTotal = taxable;
        Money taxSum = taxTotal;
        TaxTransactionRow original = txn;
        TaxReversalRow row = inOwnTx(() -> {
            reversals.insertPending(
                    ids.nextId(),
                    reference,
                    orderNo,
                    original.id,
                    "FULL",
                    taxableTotal.amount(),
                    taxSum.amount(),
                    SiteContext.currencyCode(),
                    now());
            return reversalOf(reference);
        });
        String reversalId;
        try {
            reversalId = client.createReversal(original.providerTxnId, reference, true, List.of(), null, null);
        } catch (TaxEngineException e) {
            throw new BizException(
                    TaxError.CHANNEL_TAX_UNAVAILABLE,
                    MessageText.variant(TaxError.CHANNEL_TAX_UNAVAILABLE, "taxReversalForAddressChange"),
                    e);
        }
        // 冲回完成与原交易标记 REVERSED 单独提交：之后提交新计算失败回滚时，重放走上面的“已冲回”分支只补提交
        inOwnTx(() -> {
            reversals.markCompleted(row.id, row.version, original.id, reversalId, now());
            transactions.markReversed(original.id, now());
        });
        commit(g.calculationId(), orderNo, recommitReference(orderNo, changeNo));
        return q;
    }

    /** 改地址后重新提交的 reference：子单号已被原交易占用（Stripe reference 全局唯一）。 */
    static String recommitReference(String orderNo, String changeNo) {
        return orderNo + "-" + changeNo;
    }

    /** 新计算须来自税务引擎（有 calculationId）；降级估算不能提交，抛 CHANNEL_TAX_UNAVAILABLE 由调用方重试。 */
    private static GroupTax engineCalculation(TaxQuote q, String orderNo) {
        GroupTax g = q.groups().stream()
                .filter(x -> orderNo.equals(x.groupKey()))
                .findFirst()
                .orElse(q.groups().isEmpty() ? null : q.groups().getFirst());
        if (g == null
                || g.estimated()
                || g.calculationId() == null
                || g.calculationId().isBlank()) {
            throw new BizException(
                    TaxError.CHANNEL_TAX_UNAVAILABLE,
                    MessageText.variant(TaxError.CHANNEL_TAX_UNAVAILABLE, "taxAdjustNeedsTheTax"));
        }
        return g;
    }

    private TaxTransactionRow latestCommitted(String orderNo) {
        return transactions.selectOne(new QueryWrapper<TaxTransactionRow>()
                .eq("order_no", orderNo)
                .eq("status", COMMITTED)
                .orderByDesc("created_at")
                .last("LIMIT 1"));
    }

    private static Money money(BigDecimal v) {
        return v == null ? Money.zero(SiteContext.currency()) : Money.of(v, SiteContext.currency());
    }

    private static BizException invalid(MessageText message) {
        return new BizException(TaxError.CHANNEL_TAX_REVERSE_INVALID, message);
    }

    private static BizException unavailable() {
        return new BizException(
                TaxError.CHANNEL_TAX_UNAVAILABLE,
                MessageText.variant(TaxError.CHANNEL_TAX_UNAVAILABLE, "stripeTaxIsNotConfigured"));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
