package com.yuanyuan.testplugin.supplymemory;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.CancelOutcome;
import com.yuanyuan.spi.supply.CancelReason;
import com.yuanyuan.spi.supply.CostBreakdown;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.Interception;
import com.yuanyuan.spi.supply.InventoryPort;
import com.yuanyuan.spi.supply.LineCost;
import com.yuanyuan.spi.supply.OrderPort;
import com.yuanyuan.spi.supply.PaymentMode;
import com.yuanyuan.spi.supply.PaymentOutcome;
import com.yuanyuan.spi.supply.PaymentPort;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.RejectReason;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.StockLevel;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.spi.supply.SupplyProfile;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.WalletBalance;
import com.yuanyuan.spi.supply.WalletStatement;
import com.yuanyuan.spi.supply.WalletTxn;
import com.yuanyuan.spi.supply.WalletTxnType;
import com.yuanyuan.spi.supply.WebhookPort;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 内存供应商（code {@code memory}）：货源契约的参照实现，覆盖下单、付款（预付余额）、库存与 webhook 端口，付款前可取消。
 *
 * <p>测试替身，按连接 id 在实例里记订单、库存、余额与付款（正式的包无状态，平台 SPI 规范「业务包」）。行为由连接参数控制（{@code CallContext.settings}）：
 *
 * <ul>
 *   <li>{@code stock.default}（缺省 100）、{@code stock.<变体>}：初始库存；建单时扣减，不够时拒单 OUT_OF_STOCK；变体以 {@code OOS-} 开头恒拒单；
 *   <li>{@code price.markup}（缺省 0）：供应商应付 = 预期总额 ×（1 + markup），超过可接受上限时拒单 PRICE_CHANGED；
 *   <li>{@code auto-pay}（缺省 false）：为 true 时建单后直接受理（不经平台付款）；{@code wallet.balance}（缺省 10000）：初始余额；
 *   <li>故障：{@code fault}（所有操作）或 {@code fault.<操作>}（submit、get、getBatch、findByExternalRef、cancel、pay、balance、queryStock）=
 *       RATE_LIMITED / SERVER_ERROR / AUTH_FAILED / UNKNOWN_BEFORE_CREATE / UNKNOWN_AFTER_CREATE（后两者只对 submit），可加
 *       {@code fault.<操作>.times = n} 只生效前 n 次（按连接计数）；
 *   <li>付款后续传的故障：{@code fault.submitPaid}（只在订单已由平台付款、续传 submit 时生效，可加 {@code fault.submitPaid.times}）=
 *       NEEDS_ACTION（返回需人工）/ BUSINESS_REJECTED（抛业务拒绝）/ ACCOUNT_SUSPENDED（抛账号停用）/ REJECTED_OUT_OF_STOCK（返回缺货拒单），
 *       模拟供应商扣款后又拦截、拒单或停用账号（iteration-5 #1042）。
 * </ul>
 *
 * <p>协议：第一次提交建单并返回 {@code InProgress}（状态 {@code {"stage":"CREATED"}}）；续传时返回 {@code AwaitingPayment}（或 auto-pay 时
 * {@code Accepted}）；付款后再续传返回 {@code Accepted}。同一采购单号只建一单。webhook 报文格式见 {@link MemoryWebhooks}。
 */
public class InMemorySupplierProvider implements SupplierProvider {

    static final String CODE = "memory";

    private static final SupplyProfile PROFILE = new SupplyProfile(
            EnumSet.of(
                    SupplierCapability.STOCK_QUERY,
                    SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF,
                    SupplierCapability.ORDER_BATCH_QUERY,
                    SupplierCapability.ORDER_CANCEL_BEFORE_PAYMENT,
                    SupplierCapability.PARTIAL_SHIPMENT,
                    SupplierCapability.WALLET_BALANCE,
                    SupplierCapability.WALLET_STATEMENT,
                    SupplierCapability.SANDBOX),
            EnumSet.of(FulfillmentMode.DROPSHIP_TO_CONSUMER, FulfillmentMode.SHIP_TO_WAREHOUSE),
            EnumSet.of(PaymentMode.PREPAID_WALLET),
            EnumSet.of(EventTopic.PRODUCT, EventTopic.STOCK, EventTopic.ORDER, EventTopic.LOGISTIC),
            Duration.ofSeconds(5));

    private final Map<String, Store> stores = new ConcurrentHashMap<>();
    private final Orders orders = new Orders();
    private final Payment payment = new Payment();
    private final Inventory inventory = new Inventory();
    private final MemoryWebhooks webhooks = new MemoryWebhooks();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "In-memory supplier", "1.1", PROFILE.capabilityNames());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public SupplyProfile profile() {
        return PROFILE;
    }

    @Override
    public OrderPort orders() {
        return orders;
    }

    @Override
    public Optional<PaymentPort> payment() {
        return Optional.of(payment);
    }

    @Override
    public Optional<InventoryPort> inventory() {
        return Optional.of(inventory);
    }

    @Override
    public Optional<WebhookPort> webhooks() {
        return Optional.of(webhooks);
    }

    // ---------------------------------------------------------------- 内部状态

    private static final class Order {
        final String id;
        final String purchaseOrderNo;
        final List<PurchaseLine> lines;
        final Money payable;
        SupplierOrderStatus status = SupplierOrderStatus.SUBMITTING;
        /** 经付款端口付过款（auto-pay 的不算）。 */
        boolean paid;

        Order(String id, String purchaseOrderNo, List<PurchaseLine> lines, Money payable) {
            this.id = id;
            this.purchaseOrderNo = purchaseOrderNo;
            this.lines = lines;
            this.payable = payable;
        }

        SupplierOrderRef ref() {
            return SupplierOrderRef.of(id, purchaseOrderNo);
        }

        CostBreakdown cost() {
            List<LineCost> lineCosts = lines.stream()
                    .map(l -> new LineCost(l.lineNo(), l.sourceVariantId(), l.quantity(), l.expectedUnitCost()))
                    .toList();
            Money goods = lines.stream()
                    .map(l -> l.expectedUnitCost().times(l.quantity()))
                    .reduce(Money::plus)
                    .orElseThrow();
            return new CostBreakdown(goods, payable.minus(goods), null, null, lineCosts);
        }
    }

    private static final class Store {
        final Map<String, Order> byPurchaseOrderNo = new ConcurrentHashMap<>();
        final Map<String, Order> byId = new ConcurrentHashMap<>();
        final Map<String, Long> stock = new ConcurrentHashMap<>();
        final Map<String, PaymentOutcome> payments = new ConcurrentHashMap<>();
        final Map<String, AtomicInteger> faultCounts = new ConcurrentHashMap<>();
        final AtomicInteger seq = new AtomicInteger();
        /** 余额流水（S9）：建 Store 时一笔初始充值，每次付款一笔扣款。 */
        final List<WalletTxn> txns = new java.util.concurrent.CopyOnWriteArrayList<>();

        Money balance;
    }

    private Store store(CallContext ctx) {
        return stores.computeIfAbsent(ctx.connection().connectionId(), k -> {
            Store s = new Store();
            s.balance = Money.usd(ctx.settings().getOrDefault("wallet.balance", "10000"));
            s.txns.add(new WalletTxn(
                    "MEMTXN-0",
                    WalletTxnType.RECHARGE,
                    s.balance,
                    s.balance,
                    ctx.clock().instant(),
                    "",
                    ""));
            return s;
        });
    }

    private long initialStock(CallContext ctx, String variant) {
        return Long.parseLong(
                ctx.settings().getOrDefault("stock." + variant, ctx.settings().getOrDefault("stock.default", "100")));
    }

    /** 当前操作配置的故障（按次数限制计数）；没有为 null。 */
    private String fault(CallContext ctx, String op) {
        Map<String, String> s = ctx.settings();
        String key = s.containsKey("fault." + op) ? "fault." + op : (s.containsKey("fault") ? "fault" : null);
        if (key == null) {
            return null;
        }
        String times = s.get(key + ".times");
        if (times != null) {
            int n = store(ctx)
                    .faultCounts
                    .computeIfAbsent(key, k -> new AtomicInteger())
                    .incrementAndGet();
            if (n > Integer.parseInt(times)) {
                return null;
            }
        }
        return s.get(key);
    }

    /** 通用故障（限流、5xx、鉴权）；提交专属的两种由调用处处理。 */
    private void raise(String fault, String op) {
        if (fault == null) {
            return;
        }
        switch (fault) {
            case "RATE_LIMITED" -> throw SpiException.rateLimited("memory: 429 on " + op, Duration.ofSeconds(1));
            case "SERVER_ERROR" -> throw SpiException.retryable("memory: 503 on " + op);
            case "AUTH_FAILED" -> throw SpiException.authFailed("memory: 401 on " + op);
            default -> {
                // UNKNOWN_* 只对 submit
            }
        }
    }

    private Order find(CallContext ctx, SupplierOrderRef ref) {
        Order o = store(ctx).byId.get(ref.supplierOrderId());
        if (o == null) {
            throw SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "memory: no order " + ref.supplierOrderId());
        }
        return o;
    }

    private static SupplierOrderView view(Order o) {
        boolean costed = o.status != SupplierOrderStatus.SUBMITTING && o.status != SupplierOrderStatus.AWAITING_PAYMENT;
        return new SupplierOrderView(
                o.ref(),
                o.status,
                "mem_" + o.status.name().toLowerCase(),
                costed ? o.cost() : null,
                List.of(),
                null,
                Map.of());
    }

    // ---------------------------------------------------------------- 端口

    private final class Orders implements OrderPort {

        @Override
        public SubmitOutcome submit(CallContext ctx, PurchaseOrderRequest req, AdapterState state) {
            String fault = fault(ctx, "submit");
            raise(fault, "submit");
            if ("UNKNOWN_BEFORE_CREATE".equals(fault)) {
                throw SpiException.unknownOutcome("memory: connection reset before the request arrived", null);
            }
            Store s = store(ctx);
            AdapterState created = AdapterState.of("{\"stage\":\"CREATED\"}");
            Order existing = s.byPurchaseOrderNo.get(req.purchaseOrderNo());
            if (existing == null) {
                SubmitOutcome rejected = checkAndCreate(ctx, s, req);
                if (rejected != null) {
                    return rejected;
                }
                if ("UNKNOWN_AFTER_CREATE".equals(fault)) {
                    throw SpiException.unknownOutcome("memory: read timed out after the order was created", null);
                }
                return new SubmitOutcome.InProgress(created, Duration.ofSeconds(1));
            }
            synchronized (existing) {
                if (existing.status == SupplierOrderStatus.SUBMITTING) {
                    existing.status = Boolean.parseBoolean(ctx.settings().getOrDefault("auto-pay", "false"))
                            ? SupplierOrderStatus.ACCEPTED
                            : SupplierOrderStatus.AWAITING_PAYMENT;
                }
                if (existing.status == SupplierOrderStatus.ACCEPTED
                        && existing.paid
                        && ctx.settings().containsKey("fault.submitPaid")) {
                    SubmitOutcome injected = afterPaymentFault(ctx, created);
                    if (injected != null) {
                        return injected;
                    }
                }
                return switch (existing.status) {
                    case AWAITING_PAYMENT ->
                        new SubmitOutcome.AwaitingPayment(created, existing.ref(), existing.payable);
                    case CANCELLED, REJECTED ->
                        new SubmitOutcome.Rejected(
                                created, new RejectReason(RejectReasonCode.OTHER, "cancelled", "order was cancelled"));
                    default -> new SubmitOutcome.Accepted(created, List.of(existing.ref()), existing.cost());
                };
            }
        }

        /** 付款后续传的故障（{@code fault.submitPaid}）；次数用完或未知取值为 null（照常受理）。 */
        private SubmitOutcome afterPaymentFault(CallContext ctx, AdapterState state) {
            String f = fault(ctx, "submitPaid");
            if (f == null) {
                return null;
            }
            return switch (f) {
                case "NEEDS_ACTION" ->
                    new SubmitOutcome.NeedsAction(
                            state, List.of(new Interception("MEM_HOLD", "held for review after payment", Map.of())));
                case "BUSINESS_REJECTED" ->
                    throw SpiException.businessRejected("OTHER", "memory: order rejected after payment");
                case "ACCOUNT_SUSPENDED" -> throw SpiException.accountSuspended("memory: account suspended");
                case "REJECTED_OUT_OF_STOCK" ->
                    new SubmitOutcome.Rejected(
                            state, new RejectReason(RejectReasonCode.OUT_OF_STOCK, "MEM_OOS", "after payment"));
                default -> null;
            };
        }

        private SubmitOutcome checkAndCreate(CallContext ctx, Store s, PurchaseOrderRequest req) {
            synchronized (s) {
                if (s.byPurchaseOrderNo.containsKey(req.purchaseOrderNo())) {
                    return null;
                }
                for (PurchaseLine l : req.lines()) {
                    long have = s.stock.computeIfAbsent(l.sourceVariantId(), v -> initialStock(ctx, v));
                    if (l.sourceVariantId().startsWith("OOS-") || have < l.quantity()) {
                        return new SubmitOutcome.Rejected(
                                AdapterState.EMPTY,
                                new RejectReason(RejectReasonCode.OUT_OF_STOCK, "MEM_OOS", l.sourceVariantId()));
                    }
                }
                BigDecimal markup = new BigDecimal(ctx.settings().getOrDefault("price.markup", "0"));
                Money payable = req.expectedTotal().times(BigDecimal.ONE.add(markup));
                if (payable.greaterThan(req.maxAcceptableTotal())) {
                    return new SubmitOutcome.Rejected(
                            AdapterState.EMPTY, new RejectReason(RejectReasonCode.PRICE_CHANGED, "MEM_PRICE", ""));
                }
                for (PurchaseLine l : req.lines()) {
                    s.stock.merge(l.sourceVariantId(), (long) -l.quantity(), Long::sum);
                }
                Order o = new Order("MEM-" + s.seq.incrementAndGet(), req.purchaseOrderNo(), req.lines(), payable);
                s.byPurchaseOrderNo.put(o.purchaseOrderNo, o);
                s.byId.put(o.id, o);
                return null;
            }
        }

        @Override
        public SupplierOrderView get(CallContext ctx, SupplierOrderRef ref) {
            raise(fault(ctx, "get"), "get");
            Order o = find(ctx, ref);
            synchronized (o) {
                return view(o);
            }
        }

        @Override
        public List<SupplierOrderView> getBatch(CallContext ctx, List<SupplierOrderRef> refs) {
            raise(fault(ctx, "getBatch"), "getBatch");
            Store s = store(ctx);
            List<SupplierOrderView> out = new ArrayList<>();
            for (SupplierOrderRef r : refs) {
                Order o = s.byId.get(r.supplierOrderId());
                if (o != null) {
                    synchronized (o) {
                        out.add(view(o));
                    }
                }
            }
            return out;
        }

        @Override
        public Optional<SupplierOrderView> findByExternalRef(CallContext ctx, String purchaseOrderNo) {
            raise(fault(ctx, "findByExternalRef"), "findByExternalRef");
            Order o = store(ctx).byPurchaseOrderNo.get(purchaseOrderNo);
            if (o == null) {
                return Optional.empty();
            }
            synchronized (o) {
                return Optional.of(view(o));
            }
        }

        @Override
        public CancelOutcome cancel(CallContext ctx, SupplierOrderRef ref, CancelReason reason) {
            raise(fault(ctx, "cancel"), "cancel");
            Order o = find(ctx, ref);
            synchronized (o) {
                if (o.status == SupplierOrderStatus.CANCELLED) {
                    return CancelOutcome.cancelled();
                }
                if (o.status != SupplierOrderStatus.SUBMITTING && o.status != SupplierOrderStatus.AWAITING_PAYMENT) {
                    return CancelOutcome.refused("already paid");
                }
                o.status = SupplierOrderStatus.CANCELLED;
            }
            Store s = store(ctx);
            for (PurchaseLine l : o.lines) {
                s.stock.merge(l.sourceVariantId(), (long) l.quantity(), Long::sum);
            }
            return CancelOutcome.cancelled();
        }
    }

    private final class Payment implements PaymentPort {

        @Override
        public PaymentOutcome pay(CallContext ctx, SupplierOrderRef ref, Money expected, String idempotencyKey) {
            raise(fault(ctx, "pay"), "pay");
            Store s = store(ctx);
            Order o = find(ctx, ref);
            synchronized (s) {
                PaymentOutcome done = s.payments.get(idempotencyKey);
                if (done != null) {
                    return done;
                }
                synchronized (o) {
                    if (o.status != SupplierOrderStatus.AWAITING_PAYMENT) {
                        throw SpiException.invalidRequest("memory: order " + o.id + " is " + o.status);
                    }
                    if (!o.payable.equals(expected)) {
                        throw SpiException.businessRejected(
                                RejectReasonCode.PRICE_CHANGED.name(), "memory: payable differs");
                    }
                    if (s.balance.lessThan(o.payable)) {
                        return new PaymentOutcome(PaymentOutcome.Result.INSUFFICIENT_FUNDS, o.payable, "");
                    }
                    s.balance = s.balance.minus(o.payable);
                    o.status = SupplierOrderStatus.ACCEPTED;
                    o.paid = true;
                    s.txns.add(new WalletTxn(
                            "MEMTXN-" + s.txns.size(),
                            WalletTxnType.ORDER_PAYMENT,
                            o.payable.negate(),
                            s.balance,
                            ctx.clock().instant(),
                            o.id,
                            ""));
                }
                PaymentOutcome paid =
                        new PaymentOutcome(PaymentOutcome.Result.PAID, o.payable, "MEMPAY-" + s.seq.incrementAndGet());
                s.payments.put(idempotencyKey, paid);
                return paid;
            }
        }

        @Override
        public WalletBalance balance(CallContext ctx) {
            raise(fault(ctx, "balance"), "balance");
            Store s = store(ctx);
            synchronized (s) {
                return new WalletBalance(s.balance, null, ctx.clock().instant());
            }
        }

        /** 余额流水（S9）：按 [from, to) 过滤，每页 {@code wallet.page-size}（缺省 2）条，游标是下一页起始序号。 */
        @Override
        public WalletStatement statement(CallContext ctx, Instant from, Instant to, String cursor) {
            raise(fault(ctx, "statement"), "statement");
            Store s = store(ctx);
            List<WalletTxn> window = s.txns.stream()
                    .filter(t -> !t.eventTime().isBefore(from) && t.eventTime().isBefore(to))
                    .toList();
            int size = Integer.parseInt(ctx.settings().getOrDefault("wallet.page-size", "2"));
            int start = cursor == null ? 0 : Integer.parseInt(cursor);
            int end = Math.min(window.size(), start + size);
            return new WalletStatement(
                    window.subList(Math.min(start, end), end), end < window.size() ? String.valueOf(end) : null);
        }
    }

    private final class Inventory implements InventoryPort {

        @Override
        public List<StockLevel> queryStock(CallContext ctx, List<String> sourceVariantIds) {
            raise(fault(ctx, "queryStock"), "queryStock");
            Store s = store(ctx);
            return sourceVariantIds.stream()
                    .filter(v -> !v.startsWith("OOS-"))
                    .map(v -> new StockLevel(
                            v,
                            "",
                            Math.max(0, s.stock.computeIfAbsent(v, x -> initialStock(ctx, x))),
                            ctx.clock().instant()))
                    .collect(Collectors.toList());
        }
    }

    /** 声明的推送主题（测试用）。 */
    static Set<EventTopic> topics() {
        return PROFILE.pushTopics();
    }
}
