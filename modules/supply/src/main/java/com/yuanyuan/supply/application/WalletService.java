package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.supply.SupplierWalletToppedUp;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.PaymentPort;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.WalletBalance;
import com.yuanyuan.spi.supply.WalletStatement;
import com.yuanyuan.spi.supply.WalletTxn;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.api.SupplyFinanceApi;
import com.yuanyuan.supply.domain.WalletRecon;
import com.yuanyuan.supply.infrastructure.ClaimRepository;
import com.yuanyuan.supply.infrastructure.ClaimRepository.ClaimRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import com.yuanyuan.supply.infrastructure.WalletRepository;
import com.yuanyuan.supply.infrastructure.WalletRepository.DiffRow;
import com.yuanyuan.supply.infrastructure.WalletRepository.PoRef;
import com.yuanyuan.supply.infrastructure.WalletRepository.TxnRow;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 供应商资金（平台 SPI S9 步骤 4–6，供应链页「7. 对账 · 资金」「监控告警」；platform-spi #907、#908）。
 *
 * <ul>
 *   <li>{@link #syncStatement}（worker supply.wallet-statement，每天 04:20 洛杉矶，补拉前 3 天）：对支持余额流水的连接分页拉流水，按
 *       (connection_id, ext_txn_id) upsert（同一流水后到的覆盖）；新的 RECHARGE 发 {@code SupplierWalletToppedUp}
 *   <li>{@link #reconcile}（同一任务，流水之后）：{@link WalletRecon#diff} 的差异先 PENDING_NEXT_DAY，次日复核仍在转 OPEN 并开 RECON_DIFF 工单，
 *       不在了 AUTO_CLOSED（跨日时点差，照 payment reconcile_diff）
 *   <li>{@link #watermark}（worker supply.wallet-watermark，每小时第 41 分）：余额取最新快照（没有就查 balance 并记快照），水位 = 近 7 天日均采购扣款 ×
 *       supply.wallet.low-days；低于水位开 WALLET_LOW（恢复后自动关闭），近 supply.wallet.idle-alert-days 天没有扣款开 WALLET_IDLE；刷新 gauge
 *       {@code shop.supply.wallet.available}、{@code shop.supply.wallet.days_left}、{@code shop.supply.recon.open_diffs}
 *   <li>WalletChanged（webhook，只带余额）只记快照，不当作流水
 * </ul>
 *
 * 余额流水与资金对账只对声明 WALLET_STATEMENT 的连接（契约 1.1，platform-spi #904）：没声明的不调 {@link PaymentPort#statement}、不对账
 * （没有流水时每张采购单都会被判成未付款）；水位仍按 WALLET_BALANCE。声明了却抛 UNSUPPORTED 的按不支持跳过（兜底）。
 */
@Service
public class WalletService implements SupplyFinanceApi {

    private static final Logger log = LoggerFactory.getLogger(WalletService.class);
    static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Los_Angeles");
    /** 补拉天数。 */
    static final int STATEMENT_LOOKBACK_DAYS = 3;

    static final int MAX_PAGES = 200;

    private final WalletRepository wallet;
    private final ClaimRepository claims;
    private final SupplierRepository suppliers;
    private final SupplierCalls calls;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final IdGenerator ids;
    private final Clock clock;
    private final ObjectProvider<MeterRegistry> meters;
    private final Map<String, AtomicReference<Double>> availableGauges = new ConcurrentHashMap<>();
    private final Map<String, AtomicReference<Double>> daysLeftGauges = new ConcurrentHashMap<>();
    private final AtomicReference<Double> openDiffsGauge = new AtomicReference<>(0d);
    private volatile boolean openDiffsRegistered;

    public WalletService(
            WalletRepository wallet,
            ClaimRepository claims,
            SupplierRepository suppliers,
            SupplierCalls calls,
            SupplyExceptions exceptions,
            SupplySettings settings,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            IdGenerator ids,
            Clock clock,
            ObjectProvider<MeterRegistry> meters) {
        this.wallet = wallet;
        this.claims = claims;
        this.suppliers = suppliers;
        this.calls = calls;
        this.exceptions = exceptions;
        this.settings = settings;
        this.events = events;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
        this.meters = meters;
    }

    /** 每日任务：各连接补拉流水并对前一业务日对账、复核前两日。返回处理的连接数。 */
    public int dailyRun() {
        if (!settings.walletReconEnabled()) {
            return 0;
        }
        LocalDate today = LocalDate.now(clock.withZone(BUSINESS_ZONE));
        int n = 0;
        for (Wallet w : wallets()) {
            if (!statementSupported(w)) {
                continue;
            }
            try {
                Instant to = clock.instant();
                syncStatement(w.connection().connectionId(), to.minus(Duration.ofDays(STATEMENT_LOOKBACK_DAYS)), to);
                reconcile(w.connection().connectionId(), today.minusDays(2), today);
                reconcile(w.connection().connectionId(), today.minusDays(1), today);
                n++;
            } catch (RuntimeException e) {
                log.warn(
                        "wallet statement / reconcile failed: connection={} error={}",
                        w.connection().connectionId(),
                        e.toString());
            }
        }
        refreshOpenDiffs();
        return n;
    }

    // ---------------------------------------------------------------- 流水

    record Wallet(SupplierRow supplier, ConnectionRow connection) {}

    /** 支持余额的启用连接（声明 WALLET_BALANCE）。 */
    List<Wallet> wallets() {
        List<Wallet> out = new ArrayList<>();
        for (ConnectionRow c : suppliers.listActiveConnections()) {
            Optional<SupplierRow> s = suppliers.findSupplier(c.supplierId());
            if (s.isEmpty() || !"ACTIVE".equals(s.get().status())) {
                continue;
            }
            if (calls.declares(s.get().providerCode(), c.connectionId(), SupplierCapability.WALLET_BALANCE)) {
                out.add(new Wallet(s.get(), c));
            }
        }
        return out;
    }

    /** 连接声明了余额流水（WALLET_STATEMENT，契约 1.1）。 */
    private boolean statementSupported(Wallet w) {
        return calls.declares(
                w.supplier().providerCode(), w.connection().connectionId(), SupplierCapability.WALLET_STATEMENT);
    }

    private Wallet wallet(String connectionId) {
        ConnectionRow c = suppliers
                .findConnectionById(connectionId)
                .orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
        SupplierRow s = suppliers
                .findSupplier(c.supplierId())
                .orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
        return new Wallet(s, c);
    }

    /**
     * 拉 [from, to) 的流水并 upsert；返回新增条数，不支持流水（没声明 WALLET_STATEMENT）的连接返回 -1、不调用供应商。
     */
    public int syncStatement(String connectionId, Instant from, Instant to) {
        Wallet w = wallet(connectionId);
        if (!statementSupported(w)) {
            return -1;
        }
        List<WalletTxn> all = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            String c0 = cursor;
            WalletStatement st;
            try {
                st = calls.call(
                        w.supplier().providerCode(),
                        connectionId,
                        null,
                        (p, ctx) -> p.payment()
                                .orElseThrow(() -> SpiException.unsupported("payment"))
                                .statement(ctx, from, to, c0));
            } catch (SpiException e) {
                if (e.kind() == SpiException.Kind.UNSUPPORTED) {
                    return -1;
                }
                throw e;
            }
            all.addAll(st.txns());
            if (st.nextCursor() == null || st.nextCursor().equals(cursor)) {
                break;
            }
            cursor = st.nextCursor();
        }
        int[] inserted = {0};
        tx.executeWithoutResult(s -> {
            Instant now = clock.instant();
            for (WalletTxn t : all) {
                TxnRow row = new TxnRow(
                        ids.nextId(),
                        w.supplier().id(),
                        connectionId,
                        t.extTxnId(),
                        t.type().name(),
                        t.amount().amount(),
                        t.amount().currency().getCurrencyCode(),
                        t.balanceAfter() == null ? null : t.balanceAfter().amount(),
                        t.eventTime(),
                        t.refOrder(),
                        t.refClaim());
                if (wallet.findTxn(connectionId, t.extTxnId()).isPresent()) {
                    wallet.updateTxn(row, now);
                    continue;
                }
                wallet.insertTxn(row, now);
                inserted[0]++;
                if (t.type() == com.yuanyuan.spi.supply.WalletTxnType.RECHARGE
                        && t.amount().isPositive()) {
                    String bizNo = connectionId + ":" + t.extTxnId();
                    events.publishEvent(new SupplierWalletToppedUp(
                            DomainEvent.newEventId(),
                            bizNo,
                            now,
                            w.supplier().id(),
                            connectionId,
                            t.extTxnId(),
                            t.amount(),
                            t.eventTime(),
                            SupplySettings.dropshipIdentity()));
                }
            }
        });
        log.info("wallet statement synced: connection={} txns={} new={}", connectionId, all.size(), inserted[0]);
        return inserted[0];
    }

    /** WalletChanged（收件箱消费事务内）：只记快照。 */
    String onWalletChanged(long supplierId, String connectionId, SupplierEvent.WalletChanged e) {
        WalletBalance b = e.balance();
        wallet.insertSnapshot(
                ids.nextId(),
                supplierId,
                connectionId,
                b.available().amount(),
                b.frozen().amount(),
                b.available().currency().getCurrencyCode(),
                "WEBHOOK",
                b.asOf() == null ? e.occurredAt() : b.asOf(),
                clock.instant());
        setGauge(
                availableGauges,
                WALLET_AVAILABLE,
                connectionId,
                b.available().amount().doubleValue());
        return null;
    }

    // ---------------------------------------------------------------- 对账

    /**
     * 对一个连接的一个业务日对账（流水已同步之后）。{@code runDay} 是对账运行日：差异首次出现记 PENDING_NEXT_DAY，之后某次运行（运行日晚于首次发现日）
     * 仍在转 OPEN 并开 RECON_DIFF 工单；未结差异这次不在了记 AUTO_CLOSED。返回这次的差异数。
     */
    public int reconcile(String connectionId, LocalDate businessDay, LocalDate runDay) {
        Wallet w = wallet(connectionId);
        Instant from = businessDay.atStartOfDay(BUSINESS_ZONE).toInstant();
        Instant to = businessDay.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        List<WalletRecon.Po> pos = new ArrayList<>();
        for (PoRef p : wallet.acceptedPos(connectionId, from, to)) {
            Set<String> refs = new HashSet<>(wallet.supplierOrderIds(p.poNo()));
            refs.add(p.poNo());
            if (p.extOrderId() != null) {
                refs.add(p.extOrderId());
            }
            pos.add(new WalletRecon.Po(p.poNo(), refs, p.actualTotal()));
        }
        List<WalletRecon.Claim> refunded = new ArrayList<>();
        for (ClaimRow c : claims.refundedToBalance(connectionId, from, to)) {
            Set<String> refs = new HashSet<>();
            refs.add(c.claimNo());
            if (c.extClaimId() != null) {
                refs.add(c.extClaimId());
            }
            refunded.add(new WalletRecon.Claim(
                    c.claimNo(), refs, c.settledAmount() == null ? BigDecimal.ZERO : c.settledAmount()));
        }
        List<WalletRecon.Txn> day = txns(wallet.txns(connectionId, from, to));
        List<WalletRecon.Txn> around =
                txns(wallet.txns(connectionId, from.minus(Duration.ofDays(1)), to.plus(Duration.ofDays(1))));
        Set<String> orderRefs = new HashSet<>(wallet.orderRefsOfConnection(connectionId));
        Set<String> claimRefs = new HashSet<>();
        for (String[] r : claims.refsOfConnection(connectionId)) {
            claimRefs.add(r[0]);
            if (r[1] != null) {
                claimRefs.add(r[1]);
            }
        }
        List<WalletRecon.Diff> diffs = WalletRecon.diff(pos, refunded, day, orderRefs, claimRefs, around);
        tx.executeWithoutResult(s -> apply(w, businessDay, runDay, diffs));
        return diffs.size();
    }

    private static List<WalletRecon.Txn> txns(List<TxnRow> rows) {
        return rows.stream()
                .map(t -> new WalletRecon.Txn(
                        t.extTxnId(),
                        t.type(),
                        t.amount(),
                        t.refOrder() == null ? "" : t.refOrder(),
                        t.refClaim() == null ? "" : t.refClaim()))
                .toList();
    }

    private void apply(Wallet w, LocalDate businessDay, LocalDate runDay, List<WalletRecon.Diff> diffs) {
        Instant now = clock.instant();
        String conn = w.connection().connectionId();
        Set<Long> still = new HashSet<>();
        for (WalletRecon.Diff d : diffs) {
            Optional<DiffRow> existing = wallet.findDiff(conn, d.type(), d.refType(), d.refId());
            if (existing.isEmpty()) {
                wallet.insertDiff(
                        new DiffRow(
                                ids.nextId(),
                                w.supplier().id(),
                                conn,
                                businessDay,
                                d.type(),
                                d.refType(),
                                d.refId(),
                                d.expected(),
                                d.actual(),
                                SiteContext.currencyCode(),
                                "PENDING_NEXT_DAY",
                                runDay,
                                null,
                                null,
                                null,
                                0),
                        now);
                log.warn("wallet recon diff found: connection={} type={} ref={}", conn, d.type(), d.refId());
                continue;
            }
            DiffRow e = existing.get();
            still.add(e.id());
            if ("PENDING_NEXT_DAY".equals(e.status()) && runDay.isAfter(e.detectedOn())) {
                if (wallet.moveDiff(e.id(), e.version(), "OPEN", d.expected(), d.actual(), null, null, now) > 0) {
                    exceptions.open(
                            w.supplier().id(),
                            SupplyExceptions.RECON_DIFF,
                            SupplyExceptions.REF_RECON_DIFF,
                            String.valueOf(e.id()),
                            d.type(),
                            d.refType() + " " + d.refId());
                }
            }
        }
        for (DiffRow p : wallet.pendingDiffs(conn, businessDay)) {
            if (!still.contains(p.id())
                    && diffs.stream()
                            .noneMatch(d ->
                                    d.type().equals(p.diffType()) && d.refId().equals(p.refId()))) {
                wallet.moveDiff(p.id(), p.version(), "AUTO_CLOSED", null, null, "matched on " + runDay, null, now);
                exceptions.closeOpen(
                        SupplyExceptions.RECON_DIFF,
                        SupplyExceptions.REF_RECON_DIFF,
                        String.valueOf(p.id()),
                        "matched");
            }
        }
    }

    // ---------------------------------------------------------------- 水位

    /** 每小时：水位与无交易告警，刷新 gauge。返回低于水位的连接数。 */
    public int watermark() {
        if (!settings.walletReconEnabled()) {
            return 0;
        }
        int low = 0;
        for (Wallet w : wallets()) {
            try {
                if (watermark(w)) {
                    low++;
                }
            } catch (RuntimeException e) {
                log.warn(
                        "wallet watermark failed: connection={} error={}",
                        w.connection().connectionId(),
                        e.toString());
            }
        }
        refreshOpenDiffs();
        return low;
    }

    /** @return 是否低于水位 */
    boolean watermark(Wallet w) {
        String conn = w.connection().connectionId();
        Instant now = clock.instant();
        BigDecimal available = currentBalance(w);
        BigDecimal avg = wallet.paymentsBetween(conn, now.minus(Duration.ofDays(7)), now)
                .divide(BigDecimal.valueOf(7), 2, RoundingMode.HALF_UP);
        Double daysLeft = avg.signum() > 0
                ? available.divide(avg, 4, RoundingMode.HALF_UP).doubleValue()
                : null;
        setGauge(availableGauges, WALLET_AVAILABLE, conn, available.doubleValue());
        setGauge(daysLeftGauges, WALLET_DAYS_LEFT, conn, daysLeft == null ? Double.NaN : daysLeft);
        BigDecimal mark = avg.multiply(BigDecimal.valueOf(settings.walletLowDays()));
        boolean low = avg.signum() > 0 && available.compareTo(mark) < 0;
        tx.executeWithoutResult(s -> {
            if (low) {
                exceptions.open(
                        w.supplier().id(),
                        SupplyExceptions.WALLET_LOW,
                        SupplyExceptions.REF_CONNECTION,
                        conn,
                        null,
                        "available " + available.toPlainString() + " < " + mark.toPlainString());
            } else {
                exceptions.closeOpen(SupplyExceptions.WALLET_LOW, SupplyExceptions.REF_CONNECTION, conn, "recovered");
            }
            Optional<Instant> last = wallet.lastPaymentAt(conn);
            boolean idle = wallet.countTxns(conn) > 0
                    && last.map(t -> t.isBefore(now.minus(Duration.ofDays(settings.walletIdleAlertDays()))))
                            .orElse(true);
            if (idle) {
                exceptions.open(
                        w.supplier().id(),
                        SupplyExceptions.WALLET_IDLE,
                        SupplyExceptions.REF_CONNECTION,
                        conn,
                        null,
                        "last payment " + last.map(Instant::toString).orElse("never"));
            } else {
                exceptions.closeOpen(SupplyExceptions.WALLET_IDLE, SupplyExceptions.REF_CONNECTION, conn, "active");
            }
        });
        return low;
    }

    /** 当前可用余额：查 balance 并记快照；查不到时取最新快照，都没有为 0。 */
    private BigDecimal currentBalance(Wallet w) {
        String conn = w.connection().connectionId();
        try {
            WalletBalance b = calls.call(
                    w.supplier().providerCode(),
                    conn,
                    null,
                    (p, ctx) -> p.payment()
                            .orElseThrow(() -> SpiException.unsupported("payment"))
                            .balance(ctx));
            tx.executeWithoutResult(s -> wallet.insertSnapshot(
                    ids.nextId(),
                    w.supplier().id(),
                    conn,
                    b.available().amount(),
                    b.frozen().amount(),
                    b.available().currency().getCurrencyCode(),
                    "QUERY",
                    b.asOf(),
                    clock.instant()));
            return b.available().amount();
        } catch (SpiException e) {
            log.warn("wallet balance query failed, using the latest snapshot: connection={} kind={}", conn, e.kind());
            return wallet.latestSnapshot(conn)
                    .map(WalletRepository.SnapshotRow::available)
                    .orElse(BigDecimal.ZERO);
        }
    }

    static final String WALLET_AVAILABLE = "shop.supply.wallet.available";
    static final String WALLET_DAYS_LEFT = "shop.supply.wallet.days_left";
    static final String RECON_OPEN_DIFFS = "shop.supply.recon.open_diffs";

    private void setGauge(Map<String, AtomicReference<Double>> gauges, String name, String conn, double value) {
        MeterRegistry r = meters.getIfAvailable();
        AtomicReference<Double> ref = gauges.computeIfAbsent(conn, k -> {
            AtomicReference<Double> a = new AtomicReference<>(value);
            if (r != null) {
                if (WALLET_AVAILABLE.equals(name)) {
                    Gauge.builder(WALLET_AVAILABLE, a, x -> x.get())
                            .tag("connection", k)
                            .register(r);
                } else {
                    Gauge.builder(WALLET_DAYS_LEFT, a, x -> x.get())
                            .tag("connection", k)
                            .register(r);
                }
            }
            return a;
        });
        ref.set(value);
    }

    private void refreshOpenDiffs() {
        MeterRegistry r = meters.getIfAvailable();
        if (r != null && !openDiffsRegistered) {
            Gauge.builder(RECON_OPEN_DIFFS, openDiffsGauge, x -> x.get()).register(r);
            openDiffsRegistered = true;
        }
        openDiffsGauge.set((double) wallet.countDiffs("OPEN", null));
    }

    // ---------------------------------------------------------------- api

    @Override
    public List<WalletOverview> walletOverview() {
        Instant now = clock.instant();
        List<WalletOverview> out = new ArrayList<>();
        for (Wallet w : wallets()) {
            String conn = w.connection().connectionId();
            Optional<WalletRepository.SnapshotRow> snap = wallet.latestSnapshot(conn);
            Currency cur = Currency.getInstance(
                    snap.map(WalletRepository.SnapshotRow::currency).orElse(SiteContext.currencyCode()));
            BigDecimal avg = wallet.paymentsBetween(conn, now.minus(Duration.ofDays(7)), now)
                    .divide(BigDecimal.valueOf(7), 2, RoundingMode.HALF_UP);
            BigDecimal available =
                    snap.map(WalletRepository.SnapshotRow::available).orElse(null);
            BigDecimal daysLeft =
                    available != null && avg.signum() > 0 ? available.divide(avg, 2, RoundingMode.HALF_UP) : null;
            BigDecimal mark = avg.multiply(BigDecimal.valueOf(settings.walletLowDays()));
            out.add(new WalletOverview(
                    w.supplier().id(),
                    w.supplier().name(),
                    conn,
                    available == null ? null : Money.of(available, cur),
                    snap.map(x -> Money.of(x.frozen(), cur)).orElse(null),
                    snap.map(WalletRepository.SnapshotRow::observedAt).orElse(null),
                    Money.of(avg, cur),
                    Money.of(mark, cur),
                    daysLeft,
                    available != null && avg.signum() > 0 && available.compareTo(mark) < 0,
                    wallet.lastPaymentAt(conn).orElse(null),
                    wallet.countDiffs("OPEN", conn) + wallet.countDiffs("PENDING_NEXT_DAY", conn)));
        }
        return out;
    }

    @Override
    public List<ReconDiffView> reconDiffs(String status, String connectionId, int limit) {
        int n = Math.max(1, Math.min(limit, 500));
        return wallet
                .listDiffs(
                        status == null || status.isBlank() ? null : status.trim(),
                        connectionId == null || connectionId.isBlank() ? null : connectionId.trim(),
                        n)
                .stream()
                .map(WalletService::view)
                .toList();
    }

    @Override
    public ReconDiffView resolveDiff(long id, int version, String outcome, String note, long operatorId) {
        if (!"RESOLVED".equals(outcome) && !"IGNORED".equals(outcome)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        if (note == null || note.isBlank() || note.length() > 500) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        DiffRow d = wallet.findDiff(id).orElseThrow(() -> new BizException(SupplyError.SUP_RECON_DIFF_NOT_FOUND));
        if (!"OPEN".equals(d.status()) && !"PENDING_NEXT_DAY".equals(d.status())) {
            throw new BizException(SupplyError.SUP_RECON_DIFF_STATUS);
        }
        tx.executeWithoutResult(s -> {
            if (wallet.moveDiff(id, version, outcome, null, null, note.strip(), operatorId, clock.instant()) == 0) {
                throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
            }
            exceptions.closeOpen(
                    SupplyExceptions.RECON_DIFF, SupplyExceptions.REF_RECON_DIFF, String.valueOf(id), outcome);
        });
        refreshOpenDiffs();
        return view(wallet.findDiff(id).orElseThrow());
    }

    static ReconDiffView view(DiffRow d) {
        Currency cur = Currency.getInstance(d.currency() == null ? SiteContext.currencyCode() : d.currency());
        return new ReconDiffView(
                d.id(),
                d.supplierId(),
                d.connectionId(),
                d.businessDay(),
                d.diffType(),
                d.refType(),
                d.refId(),
                d.expected() == null ? null : Money.of(d.expected(), cur),
                d.actual() == null ? null : Money.of(d.actual(), cur),
                d.status(),
                d.detectedOn(),
                d.note(),
                d.resolvedBy(),
                d.resolvedAt(),
                d.version());
    }
}
