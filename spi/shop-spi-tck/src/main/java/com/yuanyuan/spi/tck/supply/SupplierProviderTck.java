package com.yuanyuan.spi.tck.supply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.fail;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.CancelReason;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.OrderPort;
import com.yuanyuan.spi.supply.PaymentOutcome;
import com.yuanyuan.spi.supply.PaymentPort;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.QuoteRequest;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.supply.ShipTo;
import com.yuanyuan.spi.supply.ShippingQuote;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.spi.supply.SupplyProfileValidator;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.VerifiedMessage;
import com.yuanyuan.spi.supply.WalletStatement;
import com.yuanyuan.spi.supply.WalletTxn;
import com.yuanyuan.spi.supply.WebhookPort;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 货源契约的 TCK（平台 SPI 计划 S2 步骤 6，变更 platform-spi #310）。包的 {@code *TckTest} 继承本类，交出样例采购行与可选的钩子：
 *
 * <ul>
 *   <li>能力与端口一致：{@link #SPEC}（基类检查）加 {@link SupplyProfileValidator}（WALLET_BALANCE、webhook 与推送主题、描述与声明相同）
 *   <li>同一 {@code purchaseOrderNo} 重复提交只产生一个供应商订单；{@code InProgress} 带回状态能续传到 AwaitingPayment / Accepted
 *   <li>提交结果未知（{@code UNKNOWN_OUTCOME}）后 {@code findByExternalRef} 能查到（已建单）或确定没有（未建单，重提后只有一单）
 *   <li>方法 ↔ 能力：没声明的可选操作抛 {@code UNSUPPORTED}（cancel ↔ ORDER_CANCEL_*、updateAddress ↔ ADDRESS_UPDATE_AFTER_SUBMIT、
 *       balance ↔ WALLET_BALANCE、statement ↔ WALLET_STATEMENT（契约 1.1）、getBatch ↔ ORDER_BATCH_QUERY、findByExternalRef ↔ ORDER_LOOKUP_BY_EXTERNAL_REF）
 *   <li>付款同一幂等键只扣一次；错误分类：429 → RATE_LIMITED、5xx → RETRYABLE / UNKNOWN_OUTCOME、鉴权失败 → AUTH_FAILED
 *   <li>webhook：验签与解析对同一报文稳定（dedupKey 相同），错签名 → INVALID_REQUEST（WEBHOOK_SIGNATURE_INVALID）
 *   <li>{@link AdapterState} 超 4 KB 被拒（请求非法）；收货地址的 toString 不含个人信息
 *   <li>声明 FREIGHT_QUOTE：报价的 optionCode 能作为物流方式下单；待付款视图给出的成本合计等于应付（S3c）
 *   <li>余额流水（契约 1.1，S9，platform-spi #904）：声明 WALLET_STATEMENT 的包分页能取完、同一流水的 extTxnId 在两次查询间稳定；没声明的抛 UNSUPPORTED
 * </ul>
 *
 * <p>做不到的钩子（如人工供应商没法模拟 429）返回 {@link Optional#empty()}：对应用例以 JUnit Assumptions 跳过（报告里是 skipped，并在
 * 结束时打印一份清单），不算失败。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class SupplierProviderTck extends PackageTck {

    /** 货源契约的能力 → 端口（双向：声明了必须提供，提供了必须声明）；其余能力不对应端口，相关规则在 {@link SupplyProfileValidator}。 */
    public static final ContractSpec<SupplierProvider> SPEC = ContractSpec.of(SupplierProvider.class)
            .port("catalog", SupplierProvider::catalog, names(SupplierCapability.CATALOG_SEARCH))
            .port("inventory", SupplierProvider::inventory, names(SupplierCapability.STOCK_QUERY))
            .port("quotes", SupplierProvider::quotes, names(SupplierCapability.FREIGHT_QUOTE))
            .port(
                    "claims",
                    SupplierProvider::claims,
                    names(
                            SupplierCapability.CLAIM_REFUND,
                            SupplierCapability.CLAIM_RESHIP,
                            SupplierCapability.CLAIM_RETURN))
            .capability(names(
                    SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF,
                    SupplierCapability.ORDER_BATCH_QUERY,
                    SupplierCapability.ORDER_CANCEL_BEFORE_PAYMENT,
                    SupplierCapability.ORDER_CANCEL_AFTER_PAYMENT,
                    SupplierCapability.ADDRESS_UPDATE_AFTER_SUBMIT,
                    SupplierCapability.ORDER_MAY_SPLIT,
                    SupplierCapability.PARTIAL_SHIPMENT,
                    SupplierCapability.BRING_YOUR_OWN_LABEL,
                    SupplierCapability.WALLET_BALANCE,
                    SupplierCapability.WALLET_STATEMENT,
                    SupplierCapability.SANDBOX))
            .build();

    /** 样例收货地址（测试数据）。 */
    public static final ShipTo SAMPLE_SHIP_TO = new ShipTo(
            "Tck Buyer",
            "+1 415 555 0100",
            "tck@example.test",
            "1 Market St",
            "",
            "San Francisco",
            "CA",
            "94105",
            "US");

    /** 续传最多几轮（不睡眠，{@code retryAfter} 不等）。 */
    protected static final int MAX_ROUNDS = 10;

    /** 要注入的外部故障。 */
    public enum Fault {
        /** 供应商限流（429）。 */
        RATE_LIMITED,
        /** 供应商 5xx。 */
        SERVER_ERROR,
        /** 鉴权失败（401 / 令牌失效）。 */
        AUTH_FAILED,
        /** 提交时供应商已建单但应答丢失（读超时）。 */
        SUBMIT_UNKNOWN_AFTER_CREATE,
        /** 提交时请求没到供应商但调用方不知道（连接超时后断开）。 */
        SUBMIT_UNKNOWN_BEFORE_CREATE
    }

    private static final AtomicInteger SEQ = new AtomicInteger();
    private final String run = UUID.randomUUID().toString().substring(0, 8);
    private final List<String> skipped = new ArrayList<>();

    // ---------------------------------------------------------------- 包测试实现

    /** 样例采购行：供应商认识、有货、价格在可接受范围内的变体。 */
    protected abstract List<PurchaseLine> sampleLines();

    /** 连接参数（指向模拟服务等）；缺省为空。 */
    protected Map<String, String> settings() {
        return Map.of();
    }

    /** 凭证（测试值）；缺省为空。 */
    protected Map<String, String> credentials() {
        return Map.of();
    }

    /**
     * 让供应商出现某种故障的额外连接参数（与 {@link #settings()} 合并）；做不到返回空，相应用例跳过。
     */
    protected Optional<Map<String, String>> faultSettings(Fault fault) {
        return Optional.empty();
    }

    /**
     * 两次续传之间的外部进展（如人工供应商的运营录入、EDI 回执到达），返回下一次提交要带的状态；缺省原样返回。
     */
    protected AdapterState externalProgress(PurchaseOrderRequest req, AdapterState state) {
        return state;
    }

    /** 一个签名正确的 webhook（提供 webhook 端口的包必须给）。 */
    protected Optional<RawWebhook> signedWebhook() {
        return Optional.empty();
    }

    /** 一个签名不对的 webhook；没有时相应用例跳过。 */
    protected Optional<RawWebhook> badlySignedWebhook() {
        return Optional.empty();
    }

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final SupplierProvider provider() {
        List<SupplierProvider> found = packageUnderTest().providers().stream()
                .filter(SupplierProvider.class::isInstance)
                .map(SupplierProvider.class::cast)
                .toList();
        assertThat(found).as("supplier providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final OrderPort orders() {
        return provider().orders();
    }

    protected final CallContext ctx() {
        return TckCallContexts.of(credentials(), settings());
    }

    /** 带故障参数的上下文；包做不到该故障时跳过当前用例。 */
    protected final CallContext ctxWith(Fault fault) {
        Map<String, String> extra = faultSettings(fault).orElse(null);
        if (extra == null) {
            skip("fault hook " + fault + " not supported by this package");
        }
        Map<String, String> merged = new HashMap<>(settings());
        merged.putAll(extra);
        return TckCallContexts.of(credentials(), merged);
    }

    protected final boolean declares(SupplierCapability c) {
        return provider().profile().declares(c);
    }

    /** 每个用例一个新的采购单号。 */
    protected final String nextPurchaseOrderNo() {
        return "PO-TCK-" + run + "-" + SEQ.incrementAndGet();
    }

    protected PurchaseOrderRequest purchaseOrder(String purchaseOrderNo) {
        List<PurchaseLine> lines = sampleLines();
        Money total = lines.stream()
                .map(l -> l.expectedUnitCost().times(l.quantity()))
                .reduce(Money::plus)
                .orElseThrow();
        FulfillmentMode mode = provider().profile().fulfillmentModes().contains(FulfillmentMode.DROPSHIP_TO_CONSUMER)
                ? FulfillmentMode.DROPSHIP_TO_CONSUMER
                : FulfillmentMode.SHIP_TO_WAREHOUSE;
        return new PurchaseOrderRequest(
                purchaseOrderNo,
                mode,
                SAMPLE_SHIP_TO,
                1,
                "",
                Optional.empty(),
                lines,
                total,
                total.times(new java.math.BigDecimal("2")),
                Optional.empty());
    }

    /** 从空状态提交并续传到 InProgress 之外的结果。 */
    protected final SubmitOutcome submitToSettled(CallContext ctx, PurchaseOrderRequest req) {
        return resume(ctx, req, AdapterState.EMPTY);
    }

    protected final SubmitOutcome resume(CallContext ctx, PurchaseOrderRequest req, AdapterState from) {
        AdapterState state = from;
        for (int i = 0; i < MAX_ROUNDS; i++) {
            SubmitOutcome o = orders().submit(ctx, req, state);
            assertThat(o).as("submit outcome").isNotNull();
            assertThat(o.state()).as("every outcome carries the adapter state").isNotNull();
            if (o.settled()) {
                return o;
            }
            state = externalProgress(req, o.state());
        }
        return fail("submit did not settle within " + MAX_ROUNDS + " rounds for " + req.purchaseOrderNo());
    }

    /** 已建单的结果里的供应商订单引用。 */
    protected static List<SupplierOrderRef> refsOf(SubmitOutcome o) {
        return switch (o) {
            case SubmitOutcome.AwaitingPayment a -> List.of(a.ref());
            case SubmitOutcome.Accepted a -> a.refs();
            default -> List.of();
        };
    }

    /** 提交样例单并要求已建单，返回第一个引用。 */
    protected final SupplierOrderRef placeSampleOrder() {
        PurchaseOrderRequest req = purchaseOrder(nextPurchaseOrderNo());
        SubmitOutcome o = submitToSettled(ctx(), req);
        assertThat(o)
                .as("sample order outcome")
                .isInstanceOfAny(SubmitOutcome.AwaitingPayment.class, SubmitOutcome.Accepted.class);
        return refsOf(o).getFirst();
    }

    protected final void skip(String reason) {
        skipped.add(reason);
        Assumptions.abort(reason);
    }

    @AfterAll
    void reportSkipped() {
        if (!skipped.isEmpty()) {
            System.out.println("[SupplierProviderTck] " + getClass().getSimpleName() + " skipped: "
                    + skipped.stream().distinct().collect(Collectors.joining("; ")));
        }
    }

    // ---------------------------------------------------------------- 用例

    @Test
    public void profileIsConsistentWithPortsAndDescriptor() {
        SupplierProvider p = provider();
        assertThat(SupplyProfileValidator.violations(p))
                .as("SupplyProfileValidator")
                .isEmpty();
        assertThat(p.descriptor().contractMajor()).isEqualTo(1);
        assertThat(p.orders()).as("orders() is mandatory").isNotNull();
        assertThat(p.profile()).as("profile() is stable").isEqualTo(p.profile());
    }

    @Test
    public void inProgressResumesToASettledOutcome() {
        PurchaseOrderRequest req = purchaseOrder(nextPurchaseOrderNo());
        SubmitOutcome o = submitToSettled(ctx(), req);
        assertThat(o).isInstanceOfAny(SubmitOutcome.AwaitingPayment.class, SubmitOutcome.Accepted.class);
        assertThat(refsOf(o))
                .isNotEmpty()
                .allSatisfy(r -> assertThat(r.purchaseOrderNo()).isEqualTo(req.purchaseOrderNo()));
        if (o instanceof SubmitOutcome.Accepted a) {
            assertThat(a.cost().total().isNegative()).isFalse();
        }
    }

    @Test
    public void resubmittingTheSamePurchaseOrderNoYieldsOneSupplierOrder() {
        PurchaseOrderRequest req = purchaseOrder(nextPurchaseOrderNo());
        SubmitOutcome first = submitToSettled(ctx(), req);
        Set<String> ids = ids(refsOf(first));
        assertThat(ids).isNotEmpty();

        SubmitOutcome fromScratch = submitToSettled(ctx(), req);
        assertThat(ids(refsOf(fromScratch)))
                .as("state lost, same purchaseOrderNo")
                .isEqualTo(ids);
        SubmitOutcome fromState = resume(ctx(), req, first.state());
        assertThat(ids(refsOf(fromState)))
                .as("resubmitted with the settled state")
                .isEqualTo(ids);

        if (declares(SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF)) {
            Optional<SupplierOrderView> found = orders().findByExternalRef(ctx(), req.purchaseOrderNo());
            assertThat(found).isPresent();
            assertThat(ids).contains(found.orElseThrow().ref().supplierOrderId());
        }
    }

    @Test
    public void getAndBatchReturnTheSubmittedOrder() {
        SupplierOrderRef ref = placeSampleOrder();
        SupplierOrderView v = orders().get(ctx(), ref);
        assertThat(v.ref().supplierOrderId()).isEqualTo(ref.supplierOrderId());
        assertThat(v.status()).isNotIn(SupplierOrderStatus.REJECTED, SupplierOrderStatus.CANCELLED);

        if (declares(SupplierCapability.ORDER_BATCH_QUERY)) {
            assertThat(orders().getBatch(ctx(), List.of(ref)))
                    .extracting(x -> x.ref().supplierOrderId())
                    .containsExactly(ref.supplierOrderId());
        } else {
            batchOrUnsupported(ref);
        }
    }

    private void batchOrUnsupported(SupplierOrderRef ref) {
        try {
            assertThat(orders().getBatch(ctx(), List.of(ref)))
                    .extracting(x -> x.ref().supplierOrderId())
                    .containsExactly(ref.supplierOrderId());
        } catch (SpiException e) {
            assertThat(e.kind()).as("getBatch without ORDER_BATCH_QUERY").isEqualTo(SpiException.Kind.UNSUPPORTED);
        }
    }

    /**
     * 运费预询价（平台 SPI 计划 S3c，platform-spi #348）：声明 FREIGHT_QUOTE 的包对样例行与样例地址有报价，用报价的 optionCode 作为
     * {@code preferredShippingOption}、预期总额含运费的采购单能走到已建单；待付款视图若给了成本，合计必须等于应付（平台据此分开校验货款与运费）。
     */
    @Test
    public void freightQuoteOptionCanBeUsedToSubmit() {
        if (!declares(SupplierCapability.FREIGHT_QUOTE)) {
            skip("FREIGHT_QUOTE not declared");
        }
        List<ShippingQuote> quotes = provider()
                .quotes()
                .orElseThrow()
                .quoteShipping(
                        ctx(),
                        new QuoteRequest(
                                "",
                                SAMPLE_SHIP_TO.country(),
                                SAMPLE_SHIP_TO.state(),
                                SAMPLE_SHIP_TO.postalCode(),
                                sampleLines()));
        assertThat(quotes).as("freight quotes for the sample lines").isNotEmpty();
        ShippingQuote q = quotes.getFirst();
        PurchaseOrderRequest base = purchaseOrder(nextPurchaseOrderNo());
        PurchaseOrderRequest req = new PurchaseOrderRequest(
                base.purchaseOrderNo(),
                base.mode(),
                base.shipTo(),
                base.addressVersion(),
                base.shipFromCountry(),
                Optional.of(q.optionCode()),
                base.lines(),
                base.expectedTotal().plus(q.cost()),
                base.maxAcceptableTotal().plus(q.cost()),
                base.ownLabel());
        SubmitOutcome o = submitToSettled(ctx(), req);
        assertThat(o)
                .as("outcome with the quoted shipping option")
                .isInstanceOfAny(SubmitOutcome.AwaitingPayment.class, SubmitOutcome.Accepted.class);
        if (o instanceof SubmitOutcome.AwaitingPayment a) {
            orders().get(ctx(), a.ref())
                    .costIfKnown()
                    .ifPresent(c -> assertThat(c.total())
                            .as("cost of an order awaiting payment equals the payable")
                            .isEqualTo(a.payable()));
        }
    }

    @Test
    public void lookupOfAnUnknownPurchaseOrderIsEmpty() {
        String unknown = nextPurchaseOrderNo() + "-NEVER";
        if (declares(SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF)) {
            assertThat(orders().findByExternalRef(ctx(), unknown)).isEmpty();
            return;
        }
        try {
            assertThat(orders().findByExternalRef(ctx(), unknown)).isEmpty();
        } catch (SpiException e) {
            assertThat(e.kind()).isEqualTo(SpiException.Kind.UNSUPPORTED);
        }
    }

    @Test
    public void unknownOutcomeAfterCreateIsFoundByExternalRef() {
        requireLookup();
        PurchaseOrderRequest req = purchaseOrder(nextPurchaseOrderNo());
        CallContext faulty = ctxWith(Fault.SUBMIT_UNKNOWN_AFTER_CREATE);
        assertKind(() -> submitToSettled(faulty, req), Set.of(SpiException.Kind.UNKNOWN_OUTCOME), "submit");

        Optional<SupplierOrderView> found = orders().findByExternalRef(ctx(), req.purchaseOrderNo());
        assertThat(found).as("order was created before the response was lost").isPresent();
        assertThat(found.orElseThrow().ref().purchaseOrderNo()).isEqualTo(req.purchaseOrderNo());
        assertThat(ids(refsOf(submitToSettled(ctx(), req))))
                .as("resubmitting after the lookup does not create a second order")
                .contains(found.orElseThrow().ref().supplierOrderId());
    }

    @Test
    public void unknownOutcomeBeforeCreateIsConfirmedAbsentThenResubmitted() {
        requireLookup();
        PurchaseOrderRequest req = purchaseOrder(nextPurchaseOrderNo());
        CallContext faulty = ctxWith(Fault.SUBMIT_UNKNOWN_BEFORE_CREATE);
        assertKind(() -> submitToSettled(faulty, req), Set.of(SpiException.Kind.UNKNOWN_OUTCOME), "submit");

        assertThat(orders().findByExternalRef(ctx(), req.purchaseOrderNo()))
                .as("nothing was created")
                .isEmpty();
        Set<String> ids = ids(refsOf(submitToSettled(ctx(), req)));
        assertThat(ids).hasSize(1);
        assertThat(orders().findByExternalRef(ctx(), req.purchaseOrderNo()))
                .map(v -> v.ref().supplierOrderId())
                .hasValueSatisfying(id -> assertThat(ids).contains(id));
    }

    private void requireLookup() {
        if (!declares(SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF)) {
            skip("ORDER_LOOKUP_BY_EXTERNAL_REF not declared: unknown outcomes go to manual handling");
        }
    }

    @Test
    public void undeclaredOptionalOperationsAreUnsupported() {
        SupplierOrderRef ref = placeSampleOrder();
        boolean cancel = declares(SupplierCapability.ORDER_CANCEL_BEFORE_PAYMENT)
                || declares(SupplierCapability.ORDER_CANCEL_AFTER_PAYMENT);
        if (cancel) {
            assertThat(orders().cancel(ctx(), placeSampleOrder(), CancelReason.CUSTOMER_REQUEST))
                    .isNotNull();
        } else {
            assertUnsupported(() -> orders().cancel(ctx(), ref, CancelReason.CUSTOMER_REQUEST), "cancel");
        }
        if (declares(SupplierCapability.ADDRESS_UPDATE_AFTER_SUBMIT)) {
            assertThat(orders().updateAddress(ctx(), ref, SAMPLE_SHIP_TO)).isNotNull();
        } else {
            assertUnsupported(() -> orders().updateAddress(ctx(), ref, SAMPLE_SHIP_TO), "updateAddress");
        }
        Optional<PaymentPort> payment = provider().payment();
        if (payment.isPresent()) {
            if (declares(SupplierCapability.WALLET_BALANCE)) {
                assertThat(payment.orElseThrow().balance(ctx())).isNotNull();
            } else {
                assertUnsupported(() -> payment.orElseThrow().balance(ctx()), "balance");
            }
            if (!declares(SupplierCapability.WALLET_STATEMENT)) {
                Instant now = Instant.now(ctx().clock());
                assertUnsupported(
                        () -> payment.orElseThrow().statement(ctx(), now.minus(Duration.ofDays(1)), now, null),
                        "statement");
            }
        }
    }

    @Test
    public void paymentIsIdempotentPerKey() {
        Optional<PaymentPort> payment = provider().payment();
        if (payment.isEmpty()) {
            skip("no payment port");
        }
        SubmitOutcome o = submitToSettled(ctx(), purchaseOrder(nextPurchaseOrderNo()));
        if (!(o instanceof SubmitOutcome.AwaitingPayment awaiting)) {
            skip("sample order does not wait for payment");
            return;
        }
        String key = "PAY-" + awaiting.ref().purchaseOrderNo();
        PaymentOutcome first = payment.orElseThrow().pay(ctx(), awaiting.ref(), awaiting.payable(), key);
        PaymentOutcome again = payment.orElseThrow().pay(ctx(), awaiting.ref(), awaiting.payable(), key);
        assertThat(first.result()).isIn(PaymentOutcome.Result.PAID, PaymentOutcome.Result.PENDING);
        assertThat(again).as("same key, same payment").isEqualTo(first);
    }

    /** 余额流水最多翻几页（防止游标不前进导致死循环）。 */
    protected static final int MAX_STATEMENT_PAGES = 50;

    /** 取完 [from, to) 的全部流水；不支持返回 null。 */
    private List<WalletTxn> statementAll(PaymentPort payment, Instant from, Instant to) {
        List<WalletTxn> all = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < MAX_STATEMENT_PAGES; page++) {
            WalletStatement st;
            try {
                st = payment.statement(ctx(), from, to, cursor);
            } catch (SpiException e) {
                if (e.kind() == SpiException.Kind.UNSUPPORTED) {
                    return null;
                }
                throw e;
            }
            assertThat(st).as("statement page").isNotNull();
            all.addAll(st.txns());
            if (st.nextCursor() == null) {
                return all;
            }
            assertThat(st.nextCursor()).as("cursor must advance").isNotEqualTo(cursor);
            cursor = st.nextCursor();
        }
        fail("statement paging did not end within " + MAX_STATEMENT_PAGES + " pages");
        return all;
    }

    @Test
    public void walletStatementPagingEnds() {
        Optional<PaymentPort> payment = provider().payment();
        if (payment.isEmpty() || !declares(SupplierCapability.WALLET_STATEMENT)) {
            skip("WALLET_STATEMENT not declared");
            return;
        }
        Instant now = Instant.now(ctx().clock());
        List<WalletTxn> all = statementAll(payment.orElseThrow(), now.minus(Duration.ofDays(30)), now.plusSeconds(60));
        assertThat(all)
                .as("WALLET_STATEMENT is declared: statement must not be UNSUPPORTED")
                .isNotNull();
        for (WalletTxn t : all) {
            assertThat(t.eventTime()).as("txn %s inside window", t.extTxnId()).isBefore(now.plusSeconds(61));
        }
    }

    @Test
    public void walletStatementIdsAreStable() {
        Optional<PaymentPort> payment = provider().payment();
        if (payment.isEmpty() || !declares(SupplierCapability.WALLET_STATEMENT)) {
            skip("WALLET_STATEMENT not declared");
            return;
        }
        Instant now = Instant.now(ctx().clock());
        Instant from = now.minus(Duration.ofDays(30));
        Instant to = now.plusSeconds(60);
        List<WalletTxn> first = statementAll(payment.orElseThrow(), from, to);
        assertThat(first)
                .as("WALLET_STATEMENT is declared: statement must not be UNSUPPORTED")
                .isNotNull();
        List<WalletTxn> again = statementAll(payment.orElseThrow(), from, to);
        Map<String, WalletTxn> a = first.stream().collect(Collectors.toMap(WalletTxn::extTxnId, t -> t, (x, y) -> x));
        assertThat(a).as("extTxnId unique within a statement").hasSize(first.size());
        for (WalletTxn t : again) {
            if (a.containsKey(t.extTxnId())) {
                assertThat(t.amount())
                        .as("same txn %s, same amount", t.extTxnId())
                        .isEqualTo(a.get(t.extTxnId()).amount());
                assertThat(t.type()).isEqualTo(a.get(t.extTxnId()).type());
            }
        }
        assertThat(again.stream().map(WalletTxn::extTxnId).collect(Collectors.toSet()))
                .as("second read contains every txn of the first")
                .containsAll(a.keySet());
    }

    @Test
    public void rateLimitsAreClassified() {
        assertReadFails(Fault.RATE_LIMITED, Set.of(SpiException.Kind.RATE_LIMITED));
    }

    @Test
    public void serverErrorsAreClassified() {
        assertReadFails(Fault.SERVER_ERROR, Set.of(SpiException.Kind.RETRYABLE, SpiException.Kind.UNKNOWN_OUTCOME));
    }

    @Test
    public void authFailuresAreClassified() {
        assertReadFails(Fault.AUTH_FAILED, Set.of(SpiException.Kind.AUTH_FAILED));
    }

    private void assertReadFails(Fault fault, Set<SpiException.Kind> kinds) {
        CallContext faulty = ctxWith(fault);
        SupplierOrderRef ref = placeSampleOrder();
        SpiException e = assertKind(() -> orders().get(faulty, ref), kinds, "get under " + fault);
        assertThat(e.notSent()).as("only the runtime marks not-sent").isFalse();
    }

    @Test
    public void webhookVerificationAndParsingAreStable() {
        Optional<WebhookPort> port = provider().webhooks();
        if (port.isEmpty()) {
            skip("no webhook port");
        }
        RawWebhook raw =
                signedWebhook().orElseGet(() -> fail("a package with webhooks() must override signedWebhook()"));
        WebhookPort w = port.orElseThrow();
        VerifiedMessage m1 = w.verify(ctx(), raw);
        VerifiedMessage m2 = w.verify(ctx(), raw);
        assertThat(m1.dedupKey()).isNotBlank().isEqualTo(m2.dedupKey());
        List<SupplierEvent> e1 = w.parse(ctx(), m1);
        List<SupplierEvent> e2 = w.parse(ctx(), m2);
        assertThat(e1).isNotEmpty();
        assertThat(e1)
                .extracting(SupplierEvent::dedupKey)
                .allSatisfy(k -> assertThat(k).isNotBlank());
        assertThat(e1)
                .extracting(SupplierEvent::dedupKey)
                .isEqualTo(e2.stream().map(SupplierEvent::dedupKey).toList());
        assertThat(e1).isEqualTo(e2);
        assertThat(w.ackBody()).isNotNull();
    }

    @Test
    public void badWebhookSignaturesAreInvalidRequests() {
        Optional<WebhookPort> port = provider().webhooks();
        if (port.isEmpty()) {
            skip("no webhook port");
        }
        RawWebhook bad = badlySignedWebhook().orElse(null);
        if (bad == null) {
            skip("badlySignedWebhook() not provided");
        }
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> port.orElseThrow().verify(ctx(), bad));
        assertThat(e).as("verify of a bad signature").isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(SupplyReasons.WEBHOOK_SIGNATURE_INVALID);
    }

    @Test
    public void adapterStateOver4KbIsRejected() {
        String big = "{\"s\":\"" + "x".repeat(AdapterState.MAX_BYTES) + "\"}";
        SpiException e = catchThrowableOfType(SpiException.class, () -> AdapterState.of(big));
        assertThat(e).isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(SupplyReasons.ADAPTER_STATE_TOO_LARGE);
    }

    @Test
    public void shipToToStringHidesTheBuyer() {
        assertThat(SAMPLE_SHIP_TO.toString()).doesNotContain("Tck Buyer", "555", "tck@", "Market", "94105");
    }

    @Test
    public void healthReturnsAStatus() {
        HealthStatus h = provider().health(ctx());
        assertThat(h).isNotNull();
        assertThat(h.checkedAt()).isNotNull();
    }

    // ---------------------------------------------------------------- 工具

    protected static Set<String> ids(List<SupplierOrderRef> refs) {
        return refs.stream().map(SupplierOrderRef::supplierOrderId).collect(Collectors.toSet());
    }

    protected static SpiException assertKind(Runnable call, Set<SpiException.Kind> kinds, String what) {
        SpiException e = catchThrowableOfType(SpiException.class, call::run);
        assertThat(e).as(what + " throws SpiException").isNotNull();
        assertThat(e.kind()).as(what + " kind").isIn(kinds);
        return e;
    }

    private static void assertUnsupported(Runnable call, String what) {
        assertKind(call, Set.of(SpiException.Kind.UNSUPPORTED), what + " without its capability");
    }

    private static String[] names(SupplierCapability... cs) {
        return Arrays.stream(cs).map(Enum::name).toArray(String[]::new);
    }
}
