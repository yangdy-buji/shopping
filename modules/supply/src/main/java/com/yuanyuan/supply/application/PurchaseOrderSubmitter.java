package com.yuanyuan.supply.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.Interception;
import com.yuanyuan.spi.supply.PaymentOutcome;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.QuoteRequest;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.ShippingQuote;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.domain.FreightCheck;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.FreightQuoteRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoUpdate;
import com.yuanyuan.supply.infrastructure.SupplierOrderRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 采购单提交循环（卡 S3 步骤 4；worker 任务 supply.po-submit 每 30 秒调用 {@link #runDue()}）。
 *
 * <p>每张到期的采购单：先以条件更新认领（租约 + version），事务外经运行时调用接入包，再开新事务按结果写回（{@code AdapterState} 每次原样落库）。
 * 一轮里能立即继续的步骤（待提交 → 提交中、待付款 → 付款 → 续传取受理）连续做，最多 {@value #MAX_STEPS} 步。
 *
 * <ul>
 *   <li>{@code InProgress}：按 retryAfter 再来；{@code AwaitingPayment}：校验应付 ≤ 可接受上限后付款（超出开 PRICE_ABOVE_MAX 工单、不付款）；
 *       {@code Accepted}：受理并发事件；{@code NeedsAction}：需人工 + 工单；{@code Rejected}：按原因换源，没有可换的发 PurchaseOrderFailed。
 *   <li>错误按 {@code SpiException.Kind}：RETRYABLE / RATE_LIMITED / QUOTA_EXHAUSTED 指数退避（上限 supply.po.retry-max-backoff，限流按
 *       retryAfter）；AUTH_FAILED 连接置 ERROR + 工单 + 退避；ACCOUNT_SUSPENDED 连接冻结 + 工单 + 换源；INVALID_REQUEST、UNSUPPORTED 需人工；
 *       BUSINESS_REJECTED 按拒单处理。
 *   <li><b>UNKNOWN_OUTCOME 不盲重试</b>：声明了 ORDER_LOOKUP_BY_EXTERNAL_REF 时先 {@code findByExternalRef(po_no)}：查到按查到的状态推进
 *       （已受理且有成本直接受理；取消 / 拒绝按拒单；其余用已存的续传状态继续协议，供应商按采购单号幂等不会再建一单），查不到才从头重新提交；
 *       没声明的转人工（NEEDS_ACTION + UNKNOWN_OUTCOME 工单）、不重提（总控决定 S4）。
 *   <li>有待处理的取消请求时不付款（交给 supply.po-cancel）。
 *   <li><b>已付</b>（iteration-5 #1042）：以 {@code paid_at} 判定（{@link PurchaseOrderWriter#paid}），付款成功、处理中或无应付时写入、不再覆盖；
 *       已付的单只续传 submit、不再付款，付款后被拒、被拦（业务拒绝）或账号停用都停住开 PAID_NOT_ACCEPTED 工单，不自动换源。
 *   <li><b>运费预询价</b>（S3c，platform-spi #348）：声明 FREIGHT_QUOTE 的提供方在首次提交前先 {@code quoteShipping}，选中的方式作为
 *       {@code preferredShippingOption} 下单，预期总额与上限改为「货款 + 运费」；付款前按货款上限与运费上限分开判定（拿不到应付拆分时比总额）。
 *       没声明的提供方口径不变（只比货款）。
 * </ul>
 */
@Component
public class PurchaseOrderSubmitter {

    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderSubmitter.class);

    static final int MAX_STEPS = 6;
    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration BASE_BACKOFF = Duration.ofSeconds(30);
    static final Duration FUNDS_RETRY = Duration.ofHours(1);
    static final Duration PAY_PENDING_RECHECK = Duration.ofSeconds(30);

    /** last_action 标记。 */
    static final String LOOKUP_REQUIRED = "LOOKUP_REQUIRED";

    static final String PAID = PurchaseOrderWriter.PAID;

    /** 发货国（一期只有美国仓）。 */
    static final String SHIP_FROM = "US";

    static final List<String> LOOP_STATUSES = List.of(
            PurchaseOrderStatus.PENDING.name(),
            PurchaseOrderStatus.SUBMITTING.name(),
            PurchaseOrderStatus.AWAITING_PAYMENT.name(),
            PurchaseOrderStatus.AWAITING_FUNDS.name());

    private final PurchaseOrderRepository pos;
    private final SupplierOrderRepository supplierOrders;
    private final CancelRequestRepository cancelRequests;
    private final SupplierRepository suppliers;
    private final PurchaseOrderWriter writer;
    private final SupplierCalls calls;
    private final ShipToCodec codec;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    public PurchaseOrderSubmitter(
            PurchaseOrderRepository pos,
            SupplierOrderRepository supplierOrders,
            CancelRequestRepository cancelRequests,
            SupplierRepository suppliers,
            PurchaseOrderWriter writer,
            SupplierCalls calls,
            ShipToCodec codec,
            SupplyExceptions exceptions,
            SupplySettings settings,
            IdGenerator ids,
            Clock clock,
            PlatformTransactionManager txm) {
        this.pos = pos;
        this.supplierOrders = supplierOrders;
        this.cancelRequests = cancelRequests;
        this.suppliers = suppliers;
        this.writer = writer;
        this.calls = calls;
        this.codec = codec;
        this.exceptions = exceptions;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    /** 处理到期的采购单；开关关闭时不做。返回处理的张数。 */
    public int runDue() {
        if (!settings.submitEnabled()) {
            return 0;
        }
        List<Long> due = pos.dueForSubmit(LOOP_STATUSES, clock.instant(), 50);
        for (Long id : due) {
            try {
                process(id);
            } catch (RuntimeException e) {
                log.error("purchase order {} submit round failed", id, e);
            }
        }
        return due.size();
    }

    /** 处理一张（认领不到即跳过）。 */
    public void process(long id) {
        for (int step = 0; step < MAX_STEPS; step++) {
            Optional<PoRow> claimed = claim(id);
            if (claimed.isEmpty()) {
                return;
            }
            if (!step(claimed.get())) {
                return;
            }
        }
    }

    private Optional<PoRow> claim(long id) {
        Optional<PoRow> found = pos.findPo(id);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        PoRow po = found.get();
        Instant now = clock.instant();
        if (!PurchaseOrderStatus.valueOf(po.status()).inSubmitLoop()
                || po.nextAttemptAt() == null
                || po.nextAttemptAt().isAfter(now)) {
            return Optional.empty();
        }
        if (pos.claim(id, po.version(), now, now.plus(LEASE)) == 0) {
            return Optional.empty();
        }
        return pos.findPo(id);
    }

    /** 做一步；true = 立即继续下一步。 */
    private boolean step(PoRow po) {
        return switch (PurchaseOrderStatus.valueOf(po.status())) {
            case PENDING ->
                write(() -> move(
                        po,
                        PurchaseOrderStatus.SUBMITTING,
                        schedule(clock.instant(), "START").withSubmittedAt(clock.instant())));
            case AWAITING_FUNDS ->
                write(() -> move(po, PurchaseOrderStatus.AWAITING_PAYMENT, schedule(clock.instant(), "FUNDS_RETRY")));
            case SUBMITTING -> {
                if (LOOKUP_REQUIRED.equals(po.lastAction())) {
                    yield lookup(po);
                }
                yield needsFreightQuote(po) ? quote(po) : submit(po);
            }
            // 已付以 paid_at 为准（iteration-5 #1042）：付款成功 / 处理中 / 无应付时写入且不再覆盖，之后只续传 submit 等供应商确认。
            // 原先只看 last_action = PAID，付款后续传遇到需人工、业务拒绝时被改写，人工重试会再付一次。
            case AWAITING_PAYMENT -> PurchaseOrderWriter.paid(po) ? submit(po) : pay(po);
            default -> false;
        };
    }

    // ---------------------------------------------------------------- 提交

    private boolean submit(PoRow po) {
        PurchaseOrderRequest req = request(po);
        AdapterState state = po.adapterState() == null ? AdapterState.EMPTY : AdapterState.of(po.adapterState());
        SubmitOutcome outcome;
        try {
            outcome = calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.orders().submit(ctx, req, state));
        } catch (SpiException e) {
            return onError(po, "SUBMIT", e);
        }
        return tx.execute(s -> {
            writer.recordCall(po, "SUBMIT", outcome.getClass().getSimpleName(), null);
            return onOutcome(po, outcome);
        });
    }

    /**
     * 按供应商提交结果写回采购单（调用方事务内）：InProgress 存续传状态、attempt 加一，按 retryAfter 排下一轮，retryAfter 为 0 时返回 true 立即继续。
     * AwaitingPayment：提交中的写供应商订单（AWAITING_PAYMENT、应付金额），转 AWAITING_PAYMENT 并记外部单号与应付；已付款后供应商仍显示待付款的 30 秒后再看，
     * 保持 PAID 标记。
     * Accepted 交 writer.accepted；NeedsAction 提交中的转 NEEDS_ACTION（其余停在原状态）并开 NEEDS_ACTION 异常（已付款的开 PAID_NOT_ACCEPTED）；
     * Rejected 交 writer.rejected 按拒单处理。
     */
    private boolean onOutcome(PoRow po, SubmitOutcome outcome) {
        Instant now = clock.instant();
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        String state = outcome.state().isEmpty() ? null : outcome.state().json();
        return switch (outcome) {
            case SubmitOutcome.InProgress p -> {
                Duration wait = p.retryAfter();
                boolean now0 = wait.isZero();
                move(
                        po,
                        status,
                        schedule(now.plus(wait), actionAfterSubmit(po))
                                .withState(state)
                                .withAttempt());
                yield now0;
            }
            case SubmitOutcome.AwaitingPayment a -> {
                if (status == PurchaseOrderStatus.SUBMITTING) {
                    supplierOrders.upsertSupplierOrder(
                            idFor(),
                            po.supplierId(),
                            po.id(),
                            a.ref().supplierOrderId(),
                            null,
                            SupplierOrderStatus.AWAITING_PAYMENT.name(),
                            a.payable().amount(),
                            po.currency(),
                            null,
                            null,
                            now);
                    yield move(
                            po,
                            PurchaseOrderStatus.AWAITING_PAYMENT,
                            schedule(now, "SUBMIT")
                                    .withState(state)
                                    .withExt(a.ref().supplierOrderId(), a.payable()));
                }
                // 付款后供应商仍显示待付款（对方状态滞后于扣款）：稍后再看，保持“已付”标记
                move(
                        po,
                        status,
                        schedule(now.plus(PAY_PENDING_RECHECK), actionAfterSubmit(po))
                                .withState(state));
                yield false;
            }
            case SubmitOutcome.Accepted a -> {
                writer.accepted(po, a.refs(), a.cost(), state);
                yield false;
            }
            case SubmitOutcome.NeedsAction n -> {
                String reasons = n.reasons().stream().map(Interception::code).collect(Collectors.joining(","));
                if (status == PurchaseOrderStatus.SUBMITTING) {
                    move(
                            po,
                            PurchaseOrderStatus.NEEDS_ACTION,
                            stop("NEEDS_ACTION", reasons).withState(state));
                } else {
                    move(po, status, stop("NEEDS_ACTION", reasons).withState(state));
                }
                // 已付款的单开 PAID_NOT_ACCEPTED：不进 AI 分诊（NEEDS_ACTION 可被建议换源），运营核对后重试只续传、不再付款
                boolean paid = PurchaseOrderWriter.paid(po);
                exceptions.open(
                        po.supplierId(),
                        paid ? SupplyExceptions.PAID_NOT_ACCEPTED : SupplyExceptions.NEEDS_ACTION,
                        SupplyExceptions.REF_PO,
                        po.poNo(),
                        reasons,
                        paid
                                ? "supplier intercepted the order after payment; retry continues without paying again,"
                                        + " switch source only after the supplier refunds"
                                : "supplier intercepted the order");
                yield false;
            }
            case SubmitOutcome.Rejected r -> {
                writer.rejected(po, r.reason().code().name(), r.reason().rawCode(), state, false);
                yield false;
            }
        };
    }

    /** submit 之后留在提交循环时写回的 last_action：已付的保持不变（null = 不改），其余记 SUBMIT。已付判定见 {@link PurchaseOrderWriter#paid}。 */
    static String actionAfterSubmit(PoRow po) {
        return PurchaseOrderWriter.paid(po) ? null : "SUBMIT";
    }

    // ---------------------------------------------------------------- 运费预询价（S3c，platform-spi #348）

    /** 还没开始协议（无续传状态）、没有预询过、提供方声明了 FREIGHT_QUOTE；没声明的记一条日志，按只比货款的口径继续。 */
    private boolean needsFreightQuote(PoRow po) {
        if (po.adapterState() != null || pos.freightQuote(po.id()).isPresent()) {
            return false;
        }
        if (!calls.declares(po.providerCode(), po.connectionId(), SupplierCapability.FREIGHT_QUOTE)) {
            log.info(
                    "purchase order {}: provider {} does not declare FREIGHT_QUOTE, price check covers goods only",
                    po.poNo(),
                    po.providerCode());
            return false;
        }
        return true;
    }

    /**
     * 事务外询价，选方式（{@link FreightCheck#choose}），再在新事务里把预期总额与上限改为「货款 + 运费」。可重试类错误按提交循环退避；
     * 请求非法 / 不支持记调用后按只比货款的口径直接提交；没有可达方式按拒单 ADDRESS_UNREACHABLE（与接入包自己选不到方式时一致）。
     */
    private boolean quote(PoRow po) {
        Currency cur = Currency.getInstance(po.currency());
        ShipToDto to = codec.decrypt(po.shipToEnc());
        List<PurchaseLine> lines = requestLines(po, cur);
        List<ShippingQuote> quotes;
        try {
            QuoteRequest req = new QuoteRequest(SHIP_FROM, to.country(), to.state(), to.postalCode(), lines);
            quotes = calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.quotes()
                            .orElseThrow(() -> SpiException.unsupported("quote"))
                            .quoteShipping(ctx, req));
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.INVALID_REQUEST || e.kind() == SpiException.Kind.UNSUPPORTED) {
                log.warn(
                        "purchase order {} freight quote unusable ({}), price check covers goods only",
                        po.poNo(),
                        e.kind());
                write(() -> {
                    writer.recordCall(po, "QUOTE", e.kind().name(), e.getMessage());
                    return true;
                });
                return submit(po);
            }
            return onError(po, "QUOTE", e);
        }
        Instant now = clock.instant();
        Optional<FreightCheck.Option> chosen = FreightCheck.choose(
                quotes.stream()
                        .filter(q -> q.cost().currency().equals(cur)
                                && q.optionCode().length() <= 64)
                        .map(q -> new FreightCheck.Option(q.optionCode(), q.cost(), q.maxDays()))
                        .toList(),
                settings.freightMaxDays());
        return tx.execute(s -> {
            if (chosen.isEmpty()) {
                writer.recordCall(po, "QUOTE", "EMPTY", quotes.size() + " option(s)");
                writer.rejected(po, RejectReasonCode.ADDRESS_UNREACHABLE.name(), "no shipping option", null, false);
                return false;
            }
            FreightCheck.Option o = chosen.get();
            Money freight = o.cost();
            Money freightMax =
                    FreightCheck.freightLimit(freight, settings.freightOverrun(), settings.freightOverrunMin());
            Money goods = Money.of(po.expectedTotal(), cur);
            Money goodsMax = Money.of(po.maxAcceptableTotal(), cur);
            writer.recordCall(po, "QUOTE", "OK", o.code() + " " + freight + " (max " + freightMax + ")");
            if (!move(po, PurchaseOrderStatus.SUBMITTING, schedule(now, "QUOTE"))) {
                return false;
            }
            pos.applyFreightQuote(
                    po.id(),
                    o.code(),
                    freight.amount(),
                    freightMax.amount(),
                    goods.plus(freight).amount(),
                    goodsMax.plus(freightMax).amount(),
                    now);
            log.info(
                    "purchase order {} freight pre-quoted: {} {} (goods {} max {}, freight max {})",
                    po.poNo(),
                    o.code(),
                    freight,
                    goods,
                    goodsMax,
                    freightMax);
            return true;
        });
    }

    /**
     * 付款前判定（预询过的单）：先查一次供应商订单，接入包给出应付拆分（待付款视图的 cost）且合计等于应付时分开比较货款与运费，
     * 否则（没有拆分、合计对不上、查询失败）比较应付 ≤ 货款上限 + 运费上限。
     */
    private FreightCheck.Verdict prepaymentVerdict(PoRow po, Money payable, Money max, FreightQuoteRow fq) {
        Currency cur = payable.currency();
        Money freightMax = Money.of(fq.maxAcceptableFreight(), cur);
        Money goodsMax = max.minus(freightMax);
        Optional<Money> freight = Optional.empty();
        try {
            SupplierOrderView v = calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.orders().get(ctx, SupplierOrderRef.of(po.extOrderId(), po.poNo())));
            if (v.cost() != null
                    && v.cost().total().currency().equals(cur)
                    && v.cost().total().amount().compareTo(payable.amount()) == 0) {
                freight = Optional.of(v.cost().shipping());
            } else {
                log.info(
                        "purchase order {}: payable split unavailable, checking total against goods + freight max",
                        po.poNo());
            }
        } catch (SpiException e) {
            log.warn(
                    "purchase order {}: order query before payment failed ({}), checking total against goods + freight max",
                    po.poNo(),
                    e.kind());
        }
        return FreightCheck.judge(payable, freight, goodsMax, freightMax);
    }

    // ---------------------------------------------------------------- 反查

    private boolean lookup(PoRow po) {
        Optional<SupplierOrderView> found;
        try {
            found = calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.orders().findByExternalRef(ctx, po.poNo()));
        } catch (SpiException e) {
            return onError(po, "LOOKUP", e);
        }
        Instant now = clock.instant();
        return tx.execute(s -> {
            writer.recordCall(
                    po,
                    "LOOKUP",
                    found.isPresent() ? "FOUND" : "NOT_FOUND",
                    found.map(v -> v.status().name()).orElse(null));
            if (found.isEmpty()) {
                // 供应商侧没有：从头重新提交
                return move(
                        po,
                        PurchaseOrderStatus.SUBMITTING,
                        schedule(now, "RESUBMIT").resetState());
            }
            SupplierOrderView v = found.get();
            switch (v.status()) {
                case CANCELLED, REJECTED -> {
                    writer.rejected(po, "OTHER", "supplier order " + v.status(), null, false);
                    return false;
                }
                case ACCEPTED, IN_FULFILLMENT, PARTIALLY_SHIPPED, SHIPPED, DELIVERED -> {
                    if (v.cost() != null) {
                        writer.accepted(po, List.of(v.ref()), v.cost(), null);
                        return false;
                    }
                    return move(po, PurchaseOrderStatus.SUBMITTING, schedule(now, "CONTINUE"));
                }
                default -> {
                    // 已建单、协议未走完：用已存的续传状态继续（按采购单号幂等）
                    return move(po, PurchaseOrderStatus.SUBMITTING, schedule(now, "CONTINUE"));
                }
            }
        });
    }

    // ---------------------------------------------------------------- 付款

    /**
     * 向供应商付采购单应付款：还没有应付金额或供应商单号时不调付款，直接记 last_action = PAID 与 paid_at（付款步骤已完成：契约要求待付款必带
     * 应付与供应商单号，走到这里只能是异常数据，无法确认供应商没有扣款，按已付保守处理——不再付款、不自动换源）；有待处理的取消请求时停住（PAY_HELD）。
     * 付款前比上限：有运费预询价的货款与运费分开判定，否则比 max_acceptable_total；超了停住（PAY_BLOCKED）并开 PRICE_ABOVE_MAX 异常。
     * 以 poNo + ":pay" 为幂等键调用付款，SpiException 交 onError；PAID 写供应商订单 ACCEPTED 并记 last_action = PAID 与 paid_at（之后只续传
     * submit），PENDING 同样记 paid_at（款可能已扣，不得再付或换源），30 秒后续传。
     * 余额不足转 AWAITING_FUNDS、1 小时后重付，并开 AWAITING_FUNDS 异常。
     */
    private boolean pay(PoRow po) {
        Instant now = clock.instant();
        Currency cur = Currency.getInstance(po.currency());
        if (po.payable() == null || po.extOrderId() == null) {
            return write(() -> move(
                    po,
                    PurchaseOrderStatus.AWAITING_PAYMENT,
                    schedule(now, PAID).withPaidAt(now)));
        }
        Money payable = Money.of(po.payable(), cur);
        Money max = Money.of(po.maxAcceptableTotal(), cur);
        if (!cancelRequests.pendingCancelsOf(po.poNo()).isEmpty()) {
            return write(() -> move(po, PurchaseOrderStatus.AWAITING_PAYMENT, stop("PAY_HELD", "cancel requested")));
        }
        Optional<FreightQuoteRow> fq = pos.freightQuote(po.id());
        FreightCheck.Verdict verdict = fq.isPresent()
                ? prepaymentVerdict(po, payable, max, fq.get())
                : payable.greaterThan(max) ? FreightCheck.Verdict.PRICE_ABOVE_MAX : FreightCheck.Verdict.OK;
        if (verdict != FreightCheck.Verdict.OK) {
            return blockPayment(po, verdict, fq, payable, max, cur);
        }
        PaymentOutcome outcome;
        try {
            outcome = callPay(po, payable);
        } catch (SpiException e) {
            return onError(po, "PAY", e);
        }
        return applyPayOutcome(po, outcome, payable);
    }

    /** 应付超上限：停住（PAY_BLOCKED）并开 PRICE_ABOVE_MAX 异常，明细写货款与运费上限或总额上限。 */
    private boolean blockPayment(
            PoRow po,
            FreightCheck.Verdict verdict,
            Optional<FreightQuoteRow> fq,
            Money payable,
            Money max,
            Currency cur) {
        String detail = fq.isPresent()
                ? "payable " + payable + " vs goods max "
                        + max.minus(Money.of(fq.get().maxAcceptableFreight(), cur))
                        + " + freight max " + Money.of(fq.get().maxAcceptableFreight(), cur) + " (quoted "
                        + Money.of(fq.get().quotedFreight(), cur) + ")"
                : "payable " + payable + " > max " + max;
        return write(() -> {
            move(po, PurchaseOrderStatus.AWAITING_PAYMENT, stop("PAY_BLOCKED", "payable above max"));
            exceptions.open(
                    po.supplierId(),
                    SupplyExceptions.PRICE_ABOVE_MAX,
                    SupplyExceptions.REF_PO,
                    po.poNo(),
                    verdict.name(),
                    detail);
            return false;
        });
    }

    /** 以 poNo + ":pay" 为幂等键调用供应商付款（事务外）；不支持付款抛 SpiException.unsupported。 */
    private PaymentOutcome callPay(PoRow po, Money payable) {
        return calls.call(
                po.providerCode(),
                po.connectionId(),
                po.bizCode(),
                (p, ctx) -> p.payment()
                        .orElseThrow(() -> SpiException.unsupported("payment"))
                        .pay(ctx, SupplierOrderRef.of(po.extOrderId(), po.poNo()), payable, po.poNo() + ":pay"));
    }

    /** 新事务写回付款结果：PAID 写供应商订单并记 PAID，PENDING 稍后再查，余额不足转 AWAITING_FUNDS 并开异常。 */
    private boolean applyPayOutcome(PoRow po, PaymentOutcome outcome, Money payable) {
        return tx.execute(s -> {
            writer.recordCall(po, "PAY", outcome.result().name(), null);
            Instant t = clock.instant();
            return switch (outcome.result()) {
                case PAID -> {
                    supplierOrders.upsertSupplierOrder(
                            idFor(),
                            po.supplierId(),
                            po.id(),
                            po.extOrderId(),
                            null,
                            SupplierOrderStatus.ACCEPTED.name(),
                            null,
                            po.currency(),
                            t,
                            outcome.supplierPaymentId(),
                            t);
                    yield move(
                            po,
                            PurchaseOrderStatus.AWAITING_PAYMENT,
                            schedule(t, PAID).withPaidAt(t));
                }
                case PENDING -> {
                    move(
                            po,
                            PurchaseOrderStatus.AWAITING_PAYMENT,
                            schedule(t.plus(PAY_PENDING_RECHECK), PAID).withPaidAt(t));
                    yield false;
                }
                case INSUFFICIENT_FUNDS -> {
                    move(po, PurchaseOrderStatus.AWAITING_FUNDS, schedule(t.plus(FUNDS_RETRY), "PAY"));
                    exceptions.open(
                            po.supplierId(),
                            SupplyExceptions.AWAITING_FUNDS,
                            SupplyExceptions.REF_PO,
                            po.poNo(),
                            "INSUFFICIENT_FUNDS",
                            "wallet balance below " + payable);
                    yield false;
                }
            };
        });
    }

    // ---------------------------------------------------------------- 错误

    /**
     * 供应商调用抛 SpiException 时按错误类型写回采购单：事务内先比版本，已被改过就放弃，否则记调用日志。
     * 结果未知：提交且未付款时，声明 ORDER_LOOKUP_BY_EXTERNAL_REF 的转 LOOKUP_REQUIRED 反查，不能反查的转人工（UNKNOWN_OUTCOME 异常）；
     * 付款或付款后续传的退避重试。
     * 可重试、限流、额度用完退避（30 秒 × 2^attempt，上限配置 supply.po.retry-max-backoff，限流优先用 retryAfter）；鉴权失败记连接 ERROR、
     * 开 CONNECTION_AUTH 异常并退避；账号冻结记 FROZEN、开 ACCOUNT_SUSPENDED 异常，提交中或待付款的按拒单处理。
     * 业务拒绝：提交中的按拒单，其余停住并开 PAYMENT_FAILED 异常；INVALID_REQUEST、UNSUPPORTED 等转人工（INVALID_REQUEST 异常）。
     */
    private boolean onError(PoRow po, String op, SpiException e) {
        Instant now = clock.instant();
        String kind = e.kind().name();
        log.warn("purchase order {} {} failed: {} {}", po.poNo(), op, kind, e.getMessage());
        return tx.execute(s -> {
            PoRow cur = pos.findPo(po.id()).orElseThrow();
            if (cur.version() != po.version()) {
                return false;
            }
            writer.recordCall(po, op, kind, e.getMessage());
            PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
            switch (e.kind()) {
                case UNKNOWN_OUTCOME -> {
                    return onUnknownOutcome(po, op, e, status, kind, now);
                }
                case RETRYABLE, RATE_LIMITED, QUOTA_EXHAUSTED -> {
                    return backoff(po, op, e);
                }
                case AUTH_FAILED -> {
                    return onAuthFailed(po, op, e, kind, now);
                }
                case ACCOUNT_SUSPENDED -> {
                    return onAccountSuspended(po, op, e, status, kind, now);
                }
                case BUSINESS_REJECTED -> {
                    return onBusinessRejected(po, op, e, status, kind);
                }
                default -> {
                    // INVALID_REQUEST、UNSUPPORTED：不重试，人工
                    needsAction(po, SupplyExceptions.INVALID_REQUEST, kind, e.getMessage());
                    return false;
                }
            }
        });
    }

    /** 结果未知：付款或付款后续传的退避重试；提交且未付款时能反查的转 LOOKUP_REQUIRED，不能反查的转人工。 */
    private boolean onUnknownOutcome(
            PoRow po, String op, SpiException e, PurchaseOrderStatus status, String kind, Instant now) {
        if (!"SUBMIT".equals(op) || PurchaseOrderWriter.paid(po)) {
            // 付款后的续传结果未知：退避重试（backoff 不改 last_action）。反查分支只在 SUBMITTING 下处理，
            // 这里写成 LOOKUP_REQUIRED 会丢掉“已付”标记
            return backoff(po, op, e);
        }
        if (calls.declares(po.providerCode(), po.connectionId(), SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF)) {
            return move(po, status, schedule(now, LOOKUP_REQUIRED).withError(kind));
        }
        needsAction(po, SupplyExceptions.UNKNOWN_OUTCOME, kind, "result unknown and supplier cannot be queried");
        return false;
    }

    /** 鉴权失败：连接健康记 ERROR、开 CONNECTION_AUTH 异常并退避。 */
    private boolean onAuthFailed(PoRow po, String op, SpiException e, String kind, Instant now) {
        suppliers.updateHealth(po.connectionId(), "ERROR", kind + ": " + e.getMessage(), now);
        exceptions.open(
                po.supplierId(),
                SupplyExceptions.CONNECTION_AUTH,
                SupplyExceptions.REF_CONNECTION,
                po.connectionId(),
                kind,
                "authentication failed");
        return backoff(po, op, e);
    }

    /**
     * 账号冻结：连接健康记 FROZEN、开 ACCOUNT_SUSPENDED 异常；提交中或待付款的按拒单处理（已付的由 writer 停住并开 PAID_NOT_ACCEPTED，
     * 不换源），其余停住。
     */
    private boolean onAccountSuspended(
            PoRow po, String op, SpiException e, PurchaseOrderStatus status, String kind, Instant now) {
        suppliers.updateHealth(po.connectionId(), "FROZEN", kind + ": " + e.getMessage(), now);
        exceptions.open(
                po.supplierId(),
                SupplyExceptions.ACCOUNT_SUSPENDED,
                SupplyExceptions.REF_CONNECTION,
                po.connectionId(),
                kind,
                "supplier account suspended");
        if (status == PurchaseOrderStatus.SUBMITTING || status == PurchaseOrderStatus.AWAITING_PAYMENT) {
            writer.rejected(po, "ACCOUNT_SUSPENDED", e.getMessage(), null, true);
        } else {
            move(po, status, stop(op, kind));
        }
        return false;
    }

    /** 业务拒绝：提交中的按拒单；已付款的（付款后续传被拒）停住并开 PAID_NOT_ACCEPTED，其余停住并开 PAYMENT_FAILED 异常。 */
    private boolean onBusinessRejected(PoRow po, String op, SpiException e, PurchaseOrderStatus status, String kind) {
        String reason = e.reasonCode().orElse("OTHER");
        if (status == PurchaseOrderStatus.SUBMITTING) {
            writer.rejected(po, reason, e.getMessage(), null, false);
        } else if (PurchaseOrderWriter.paid(po)) {
            writer.holdPaid(po, reason, e.getMessage(), null);
        } else {
            move(po, status, stop(op, kind));
            exceptions.open(
                    po.supplierId(),
                    SupplyExceptions.PAYMENT_FAILED,
                    SupplyExceptions.REF_PO,
                    po.poNo(),
                    reason,
                    e.getMessage());
        }
        return false;
    }

    private void needsAction(PoRow po, String type, String reason, String detail) {
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(po.status());
        if (status == PurchaseOrderStatus.SUBMITTING) {
            move(po, PurchaseOrderStatus.NEEDS_ACTION, stop(type, reason));
        } else {
            move(po, status, stop(type, reason));
        }
        String d = PurchaseOrderWriter.paid(po)
                ? (detail == null ? "" : detail) + "; already paid: switch source only after the supplier refunds"
                : detail;
        exceptions.open(po.supplierId(), type, SupplyExceptions.REF_PO, po.poNo(), reason, d);
    }

    private boolean backoff(PoRow po, String op, SpiException e) {
        Instant now = clock.instant();
        Duration wait =
                e.kind() == SpiException.Kind.RATE_LIMITED && e.retryAfter().isPresent()
                        ? e.retryAfter().get()
                        : backoffFor(po.attempt(), settings.retryMaxBackoff());
        move(
                po,
                PurchaseOrderStatus.valueOf(po.status()),
                schedule(now.plus(wait), null).withError(e.kind().name()).withAttempt());
        return false;
    }

    /** 30 秒 × 2^attempt，上限 max。 */
    static Duration backoffFor(int attempt, Duration max) {
        int shift = Math.min(Math.max(attempt, 0), 16);
        Duration d = BASE_BACKOFF.multipliedBy(1L << shift);
        return d.compareTo(max) > 0 ? max : d;
    }

    // ---------------------------------------------------------------- 请求

    private List<PurchaseLine> requestLines(PoRow po, Currency cur) {
        return pos.lines(po.id()).stream()
                .map(l -> new PurchaseLine(
                        l.lineNo(), l.extVariantId(), l.qty(), Money.of(l.expectedUnitCost(), cur), Map.of()))
                .toList();
    }

    private PurchaseOrderRequest request(PoRow po) {
        Currency cur = Currency.getInstance(po.currency());
        List<PurchaseLine> lines = requestLines(po, cur);
        return new PurchaseOrderRequest(
                po.poNo(),
                FulfillmentMode.valueOf(po.mode()),
                ShipToCodec.toContract(codec.decrypt(po.shipToEnc())),
                po.addressVersion(),
                SHIP_FROM,
                pos.freightQuote(po.id()).map(FreightQuoteRow::shippingOption),
                lines,
                Money.of(po.expectedTotal(), cur),
                Money.of(po.maxAcceptableTotal(), cur),
                Optional.empty());
    }

    // ---------------------------------------------------------------- 写回辅助

    private boolean write(java.util.function.Supplier<Boolean> work) {
        Boolean r = tx.execute(s -> work.get());
        return r != null && r;
    }

    private long idFor() {
        return ids.nextId();
    }

    /** 迁移（或同状态写字段）。 */
    private boolean move(PoRow po, PurchaseOrderStatus to, Update u) {
        return writer.move(po, to, u.toPoUpdate());
    }

    /** 留在提交循环：next 到期再来。 */
    static Update schedule(Instant next, String action) {
        return new Update(next, action, null, null, false, null, null, false, null, null);
    }

    /** 离开提交循环（等人工或终态）。 */
    static Update stop(String action, String error) {
        return new Update(null, action, error, null, false, null, null, false, null, null);
    }

    /** {@link PoUpdate} 的小构造器。 */
    record Update(
            Instant next,
            String action,
            String error,
            String state,
            boolean reset,
            String extOrderId,
            Money payable,
            boolean attempt,
            Instant submittedAt,
            Instant paidAt) {

        Update withState(String s) {
            return new Update(next, action, error, s, reset, extOrderId, payable, attempt, submittedAt, paidAt);
        }

        Update resetState() {
            return new Update(next, action, error, null, true, extOrderId, payable, attempt, submittedAt, paidAt);
        }

        Update withExt(String ext, Money p) {
            return new Update(next, action, error, state, reset, ext, p, attempt, submittedAt, paidAt);
        }

        Update withError(String e) {
            return new Update(next, action, e, state, reset, extOrderId, payable, attempt, submittedAt, paidAt);
        }

        Update withAttempt() {
            return new Update(next, action, error, state, reset, extOrderId, payable, true, submittedAt, paidAt);
        }

        Update withPaidAt(Instant t) {
            return new Update(next, action, error, state, reset, extOrderId, payable, attempt, submittedAt, t);
        }

        Update withSubmittedAt(Instant t) {
            return new Update(next, action, error, state, reset, extOrderId, payable, attempt, t, paidAt);
        }

        PoUpdate toPoUpdate() {
            return new PoUpdate(
                    null,
                    state,
                    reset,
                    extOrderId,
                    payable == null ? null : payable.amount(),
                    null,
                    attempt ? 1 : 0,
                    next,
                    action,
                    error,
                    null,
                    submittedAt,
                    null,
                    null,
                    null,
                    null,
                    paidAt);
        }
    }
}
