package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.ReconcileAdminApi;
import com.yuanyuan.payment.domain.DualControl;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.BatchRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.DiffRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.LineRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 渠道日对账（{@link ReconcileAdminApi}，切片 P A18，变更 iteration-4 #363–#365）。一次对账：
 *
 * <ol>
 *   <li>事务外拉取渠道明细（fetchSettlement），写批次与明细（重跑先清本批明细与未处置差异）
 *   <li>逐行按 (provider, channel_ref, type) 匹配 pay_flow：CHARGE ↔ COLLECT（金额 = gross）与 FEE（金额 = fee，channel_ref = charge id）；
 *       REFUND ↔ REFUND（金额 = −gross）；DISPUTE（拒付 / 拒付返还，channel_ref = 渠道拒付 ID）与拒付费 FEE（channel_ref = 余额交易 ID）；
 *       PAYOUT 本地不另记，按渠道明细补写 PAYOUT 流水（账本借 PLATFORM_BANK）；ADJUSTMENT 直接进待办
 *   <li>我方缺流水先自动补单：支付按 PaymentIntent 查询后走状态推进（漏处理的 webhook），退款按渠道退款 ID 查询，手续费按渠道明细补写；
 *       补齐后记 AUTO_FIXED。补不齐的先置 PENDING_NEXT_DAY（跨日时点差），金额不一致直接 OPEN
 *   <li>当日写入、仍未对平的本地渠道流水 → LOCAL_ONLY，先置 PENDING_NEXT_DAY
 *   <li>到期复核：上一日留下的 PENDING_NEXT_DAY 重新查，已对平记 RESOLVED（note = MATCHED_NEXT_DAY），否则转 OPEN（处理时限 2 天）进待办
 * </ol>
 * 渠道调用一律在事务外；每条匹配一个短事务。线下退款流水（provider = offline）不参与。
 */
@Service
class ReconcileService implements ReconcileAdminApi {

    private static final Logger log = LoggerFactory.getLogger(ReconcileService.class);
    /**
     * 参与日对账的渠道（迭代 5 切片 5E 追加 paypal：Transaction Search；中国站 C3-1b 追加 wechatpay：交易账单，UTC 日跨两份北京日账单，
     * 由接入包按交易时间过滤，cn-#30；C3-2 追加 alipay：交易账单 zip，同样跨两份北京日账单，cn-#32）。定时任务按渠道开关 payment.reconcile.&lt;provider&gt; 跳过；没有该渠道连接的部署打开开关会对账失败。
     */
    static final Set<String> PROVIDERS = Set.of(
            CheckoutPaymentService.STRIPE,
            CheckoutPaymentService.PAYPAL,
            CheckoutPaymentService.WECHATPAY,
            CheckoutPaymentService.ALIPAY);

    static final Duration DUE = Duration.ofDays(2);
    static final String MATCHED_NEXT_DAY = "MATCHED_NEXT_DAY";

    private final PaySupport s;
    private final ReconcileMapper rec;
    private final PayTransactionMapper txns;
    private final PayOrderMapper orders;
    private final RefundMapper refunds;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final RefundEngine refundEngine;

    ReconcileService(
            PaySupport s,
            ReconcileMapper rec,
            PayTransactionMapper txns,
            PayOrderMapper orders,
            RefundMapper refunds,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            RefundEngine refundEngine) {
        this.s = s;
        this.rec = rec;
        this.txns = txns;
        this.orders = orders;
        this.refunds = refunds;
        this.channels = channels;
        this.results = results;
        this.refundEngine = refundEngine;
    }

    /** 一次对账的计数。 */
    static final class Tally {
        int diffs;
        int autos;
    }

    // ---------------------------------------------------------------- 对账

    @Override
    public ReconcileBatchView runReconcile(String provider, LocalDate day) {
        if (provider == null || !PROVIDERS.contains(provider) || day == null || !day.isBefore(today())) {
            throw new BizException(PaymentError.PAY_RECONCILE_INVALID);
        }
        s.tx(st -> rec.insertBatchIgnore(s.ids.nextId(), provider, day, s.nowUtc()));
        BatchRow batch = rec.findBatch(provider, day);
        SettlementBatchView fetched;
        try {
            fetched = channels.fetchSettlement(provider, day);
        } catch (BizException e) {
            s.tx(st -> rec.updateBatch(batch.id, "FAILED", 0, 0, 0, e.code(), null, null, s.nowUtc()));
            log.error("reconcile {} {} fetch failed: {}", provider, day, e.code());
            throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
        }
        List<LineRow> lines = s.tx(st -> {
            rec.lockBatch(provider, day);
            rec.deleteLines(batch.id);
            rec.deleteOpenDiffs(provider, day);
            for (SettlementLineView v : fetched.lines()) {
                rec.insertLine(line(batch.id, provider, v));
            }
            rec.updateBatch(batch.id, "FETCHED", fetched.lines().size(), 0, 0, null, s.nowUtc(), null, s.nowUtc());
            return rec.lines(batch.id);
        });
        Tally tally = new Tally();
        Set<String> matchedFlows = new HashSet<>();
        Map<String, String> paymentIntents = new HashMap<>();
        for (SettlementLineView v : fetched.lines()) {
            if (v.channelPaymentId() != null) {
                paymentIntents.put(v.balanceTxnId(), v.channelPaymentId());
            }
        }
        for (LineRow l : lines) {
            JobRound.item();
            try {
                match(batch, l, paymentIntents.get(l.balanceTxnId), tally, matchedFlows);
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                // 单条异常不中断整批：记差异，留人工
                log.error("reconcile line {} failed: {}", l.balanceTxnId, e.toString());
                diff(
                        batch,
                        l.channelRef,
                        l.balanceTxnId,
                        flowTypeOf(l),
                        "CHANNEL_ONLY",
                        abs(l.grossAmount),
                        null,
                        null,
                        l.currency,
                        "OPEN",
                        "error: " + e.getClass().getSimpleName(),
                        tally);
            }
        }
        localOnly(batch, tally);
        recheck(provider, day);
        s.tx(st -> rec.updateBatch(
                batch.id, "RECONCILED", lines.size(), tally.diffs, tally.autos, null, null, s.nowUtc(), s.nowUtc()));
        log.info(
                "reconcile {} {}: lines={} diffs={} autoFixed={}",
                provider,
                day,
                lines.size(),
                tally.diffs,
                tally.autos);
        return batchView(rec.findBatch(provider, day));
    }

    private LineRow line(long batchId, String provider, SettlementLineView v) {
        LineRow l = new LineRow();
        l.id = s.ids.nextId();
        l.batchId = batchId;
        l.provider = provider;
        l.channelRef = v.channelRef();
        l.balanceTxnId = v.balanceTxnId();
        l.type = v.type();
        l.category = v.reportingCategory();
        l.grossAmount = v.gross().amount();
        l.feeAmount = v.fee() == null ? BigDecimal.ZERO : v.fee().amount();
        l.netAmount =
                v.net() == null ? l.grossAmount.subtract(l.feeAmount) : v.net().amount();
        l.currency = v.gross().currency().getCurrencyCode();
        l.matchStatus = "PENDING";
        l.occurredAt = PaymentMappings.utc(v.occurredAt());
        l.createdAt = s.nowUtc();
        return l;
    }

    private void match(BatchRow batch, LineRow l, String paymentIntent, Tally tally, Set<String> matched) {
        switch (l.type) {
            case "CHARGE" -> {
                PayFlowRow f = rec.findFlow(l.provider, l.channelRef, "COLLECT");
                boolean fixed = false;
                if (f == null && refreshPayment(l, paymentIntent)) {
                    f = rec.findFlow(l.provider, l.channelRef, "COLLECT");
                    fixed = f != null;
                }
                compare(batch, l, "COLLECT", f, abs(l.grossAmount), fixed, tally, matched);
                fee(batch, l, l.channelRef, tally, matched, true);
            }
            case "REFUND" -> {
                PayFlowRow f = rec.findFlow(l.provider, l.channelRef, "REFUND");
                boolean fixed = false;
                if (f == null && refreshRefund(l.channelRef)) {
                    f = rec.findFlow(l.provider, l.channelRef, "REFUND");
                    fixed = f != null;
                }
                compare(batch, l, "REFUND", f, abs(l.grossAmount), fixed, tally, matched);
                fee(batch, l, l.channelRef, tally, matched, true);
            }
            case "DISPUTE" -> {
                String type = l.grossAmount.signum() >= 0 ? "DISPUTE_REVERSAL" : "DISPUTE";
                compare(
                        batch,
                        l,
                        type,
                        rec.findFlow(l.provider, l.channelRef, type),
                        abs(l.grossAmount),
                        false,
                        tally,
                        matched);
                // 拒付费按余额交易 ID 记（变更 iteration-4 #44），不自动补写：拒付事件补拉后由拒付处理器写入
                fee(batch, l, l.balanceTxnId, tally, matched, false);
            }
            case "PAYOUT" -> payout(l, matched);
            default -> {
                diff(
                        batch,
                        l.channelRef,
                        l.balanceTxnId,
                        "ADJUSTMENT",
                        "CHANNEL_ONLY",
                        l.grossAmount,
                        null,
                        null,
                        l.currency,
                        "OPEN",
                        l.category,
                        tally);
                s.tx(st -> rec.markLine(l.id, "DIFF"));
            }
        }
    }

    /** 比对一条主流水；我方缺 → 待次日复核，金额不符 → 待处理。 */
    private void compare(
            BatchRow batch,
            LineRow l,
            String flowType,
            PayFlowRow f,
            BigDecimal channelAmount,
            boolean fixed,
            Tally tally,
            Set<String> matched) {
        if (f == null) {
            diff(
                    batch,
                    l.channelRef,
                    l.balanceTxnId,
                    flowType,
                    "CHANNEL_ONLY",
                    channelAmount,
                    null,
                    null,
                    l.currency,
                    "PENDING_NEXT_DAY",
                    null,
                    tally);
            s.tx(st -> rec.markLine(l.id, "DIFF"));
            return;
        }
        if (f.amount.compareTo(channelAmount) != 0 || !f.currency.equals(l.currency)) {
            diff(
                    batch,
                    l.channelRef,
                    l.balanceTxnId,
                    flowType,
                    "AMOUNT_MISMATCH",
                    channelAmount,
                    f.amount,
                    f.flowNo,
                    l.currency,
                    "OPEN",
                    null,
                    tally);
            matched.add(f.flowNo);
            s.tx(st -> rec.markLine(l.id, "DIFF"));
            return;
        }
        matched.add(f.flowNo);
        s.tx(st -> {
            rec.markReconciled(f.flowNo);
            rec.markLine(l.id, fixed ? "AUTO_FIXED" : "MATCHED");
            return null;
        });
        if (fixed) {
            diff(
                    batch,
                    l.channelRef,
                    l.balanceTxnId,
                    flowType,
                    "CHANNEL_ONLY",
                    channelAmount,
                    f.amount,
                    f.flowNo,
                    l.currency,
                    "AUTO_FIXED",
                    "missed channel event replayed",
                    tally);
        }
    }

    /** 手续费：渠道明细 fee ≠ 0 时比对 FEE 流水；收款 / 退款的手续费我方缺失时按渠道明细补写（AUTO_FIXED）。 */
    private void fee(BatchRow batch, LineRow l, String ref, Tally tally, Set<String> matched, boolean autoRecord) {
        if (l.feeAmount == null || l.feeAmount.signum() == 0) {
            return;
        }
        BigDecimal amount = l.feeAmount.abs();
        PayFlowRow f = rec.findFlow(l.provider, ref, "FEE");
        if (f == null && autoRecord && recordFee(l, ref)) {
            PayFlowRow written = rec.findFlow(l.provider, ref, "FEE");
            if (written != null) {
                matched.add(written.flowNo);
                s.tx(st -> rec.markReconciled(written.flowNo));
                diff(
                        batch,
                        ref,
                        l.balanceTxnId,
                        "FEE",
                        "CHANNEL_ONLY",
                        amount,
                        amount,
                        written.flowNo,
                        l.currency,
                        "AUTO_FIXED",
                        "fee recorded from settlement",
                        tally);
                return;
            }
        }
        if (f == null) {
            diff(
                    batch,
                    ref,
                    l.balanceTxnId,
                    "FEE",
                    "CHANNEL_ONLY",
                    amount,
                    null,
                    null,
                    l.currency,
                    "PENDING_NEXT_DAY",
                    null,
                    tally);
            return;
        }
        matched.add(f.flowNo);
        if (f.amount.compareTo(amount) != 0) {
            diff(
                    batch,
                    ref,
                    l.balanceTxnId,
                    "FEE",
                    "FEE_MISMATCH",
                    amount,
                    f.amount,
                    f.flowNo,
                    l.currency,
                    "OPEN",
                    null,
                    tally);
            return;
        }
        s.tx(st -> rec.markReconciled(f.flowNo));
    }

    /** 按渠道明细补写收款 / 退款手续费（找不到所属支付尝试时不补，留差异）。 */
    private boolean recordFee(LineRow l, String ref) {
        PayTransactionRow t = "CHARGE".equals(l.type) ? txns.findByCharge(l.provider, ref) : txnOfRefund(ref);
        if (t == null) {
            return false;
        }
        PayOrderRow o = orders.findByPayNo(t.payNo);
        int direction = l.feeAmount.signum() > 0 ? -1 : 1;
        return Boolean.TRUE.equals(s.tx(st -> s.recordFlow(
                "FEE",
                direction,
                PaymentMappings.money(l.feeAmount.abs(), l.currency),
                l.provider,
                ref,
                l.balanceTxnId,
                t.payNo,
                o == null ? null : o.parentOrderNo,
                t.txnNo,
                "PAY",
                t.payNo,
                DisputeProcessor.bizCode(o))));
    }

    private PayTransactionRow txnOfRefund(String channelRefundId) {
        RefundAttemptRow a = refunds.findAttemptByChannelRefund(channelRefundId);
        if (a == null) {
            return null;
        }
        var r = refunds.findByRefundNo(a.refundNo);
        return r == null ? null : txns.findByTxnNo(r.txnNo);
    }

    /** 提现：本地不另记，按渠道明细写 PAYOUT 流水（幂等）后即对平。 */
    private void payout(LineRow l, Set<String> matched) {
        PayFlowRow f = rec.findFlow(l.provider, l.channelRef, "PAYOUT");
        if (f == null) {
            int direction = l.grossAmount.signum() < 0 ? -1 : 1;
            s.tx(st -> s.recordFlow(
                    "PAYOUT",
                    direction,
                    PaymentMappings.money(l.grossAmount.abs(), l.currency),
                    l.provider,
                    l.channelRef,
                    l.balanceTxnId,
                    null,
                    null,
                    l.channelRef,
                    "PAYOUT",
                    l.channelRef,
                    ""));
            f = rec.findFlow(l.provider, l.channelRef, "PAYOUT");
        }
        if (f != null) {
            String flowNo = f.flowNo;
            matched.add(flowNo);
            s.tx(st -> {
                rec.markReconciled(flowNo);
                rec.markLine(l.id, "MATCHED");
                return null;
            });
        }
    }

    /** 漏处理的支付事件：按 charge 或 PaymentIntent 找到尝试后查渠道并推进（写 COLLECT 流水）。 */
    private boolean refreshPayment(LineRow l, String paymentIntent) {
        PayTransactionRow t = txns.findByCharge(l.provider, l.channelRef);
        if (t == null && paymentIntent != null) {
            t = txns.findByChannelPayment(l.provider, paymentIntent);
        }
        if (t == null || t.channelPaymentId == null) {
            return false;
        }
        try {
            results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
            return true;
        } catch (BizException e) {
            log.warn("reconcile refresh payment {} failed: {}", t.txnNo, e.code());
            return false;
        }
    }

    /** 漏处理的退款事件：按渠道退款 ID 找到尝试后查询推进（写 REFUND 流水）。 */
    private boolean refreshRefund(String channelRefundId) {
        RefundAttemptRow a = refunds.findAttemptByChannelRefund(channelRefundId);
        if (a == null) {
            return false;
        }
        try {
            refundEngine.query(a.attemptNo);
            return true;
        } catch (BizException e) {
            log.warn("reconcile refresh refund {} failed: {}", a.attemptNo, e.code());
            return false;
        }
    }

    /** 当日写入、仍未对平的本地渠道流水：我方有渠道无，先待次日复核（跨日时点差）。 */
    private void localOnly(BatchRow batch, Tally tally) {
        LocalDateTime from = batch.settleDate.atStartOfDay();
        LocalDateTime to = batch.settleDate.plusDays(1).atStartOfDay();
        for (PayFlowRow f : rec.unreconciledFlows(batch.provider, from, to)) {
            diff(
                    batch,
                    f.channelRef,
                    f.balanceTxnId,
                    f.type,
                    "LOCAL_ONLY",
                    null,
                    f.amount,
                    f.flowNo,
                    f.currency,
                    "PENDING_NEXT_DAY",
                    null,
                    tally);
        }
    }

    /** 到期复核：已对平 → RESOLVED（MATCHED_NEXT_DAY），否则转 OPEN 进待办。 */
    private void recheck(String provider, LocalDate day) {
        for (DiffRow d : rec.dueRechecks(provider, day)) {
            boolean ok = settled(d);
            LocalDateTime now = s.nowUtc();
            s.tx(st -> rec.settleRecheck(
                    d.id,
                    ok ? "RESOLVED" : "OPEN",
                    ok ? MATCHED_NEXT_DAY : d.note,
                    ok ? null : now.plus(DUE),
                    ok ? now : null,
                    now));
        }
    }

    private boolean settled(DiffRow d) {
        if ("LOCAL_ONLY".equals(d.diffType)) {
            PayFlowRow f = d.channelRef == null ? null : rec.findFlow(d.provider, d.channelRef, d.flowType);
            return f != null && Boolean.TRUE.equals(f.reconciled);
        }
        PayFlowRow f = d.channelRef == null ? null : rec.findFlow(d.provider, d.channelRef, d.flowType);
        if (f == null || d.channelAmount == null || f.amount.compareTo(d.channelAmount) != 0) {
            return false;
        }
        s.tx(st -> rec.markReconciled(f.flowNo));
        return true;
    }

    private void diff(
            BatchRow batch,
            String channelRef,
            String balanceTxnId,
            String flowType,
            String diffType,
            BigDecimal channelAmount,
            BigDecimal localAmount,
            String flowNo,
            String currency,
            String status,
            String note,
            Tally tally) {
        DiffRow d = new DiffRow();
        d.id = s.ids.nextId();
        d.provider = batch.provider;
        d.batchId = batch.id;
        d.bizDate = batch.settleDate;
        d.diffType = diffType;
        d.flowType = flowType;
        d.channelRef = channelRef;
        d.balanceTxnId = balanceTxnId;
        d.flowNo = flowNo;
        d.channelAmount = channelAmount;
        d.localAmount = localAmount;
        d.currency = currency == null ? SiteContext.currencyCode() : currency;
        d.status = status;
        d.note = note == null ? null : note.length() > 255 ? note.substring(0, 255) : note;
        d.createdAt = s.nowUtc();
        if ("PENDING_NEXT_DAY".equals(status)) {
            d.recheckOn = batch.settleDate.plusDays(1);
        } else if ("OPEN".equals(status)) {
            d.dueAt = d.createdAt.plus(DUE);
        } else if ("AUTO_FIXED".equals(status)) {
            d.resolvedAt = d.createdAt;
        }
        if (s.tx(st -> rec.insertDiffIgnore(d)) > 0) {
            if ("AUTO_FIXED".equals(status)) {
                tally.autos++;
            } else {
                tally.diffs++;
            }
            if ("OPEN".equals(status)) {
                log.warn("reconcile diff {} {} {} ref={}", batch.settleDate, diffType, flowType, channelRef);
            }
        }
    }

    // ---------------------------------------------------------------- 查询与处置

    @Override
    public PageResult<ReconcileBatchView> listBatches(String provider, PageQuery page) {
        PageQuery p = page == null ? new PageQuery(1, 20) : page;
        String pv = provider == null || provider.isBlank() ? null : provider.trim();
        return PageResult.of(
                rec.batches(pv, p.size(), p.offset()).stream()
                        .map(ReconcileService::batchView)
                        .toList(),
                rec.countBatches(pv),
                p);
    }

    @Override
    public PageResult<ReconcileDiffView> listDiffs(ReconcileDiffQuery q) {
        PageQuery p = q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
        String provider = q == null || q.provider() == null || q.provider().isBlank()
                ? null
                : q.provider().trim();
        String status = q == null || q.status() == null || q.status().isBlank()
                ? null
                : q.status().trim();
        LocalDate day = q == null ? null : q.day();
        return PageResult.of(
                rec.diffs(provider, day, status, p.size(), p.offset()).stream()
                        .map(ReconcileService::diffView)
                        .toList(),
                rec.countDiffs(provider, day, status),
                p);
    }

    @Override
    public ReconcileDiffView resolveDiff(long diffId, boolean ignore, String resolution, long operatorId) {
        String text = resolution == null ? null : resolution.strip();
        if (text == null || text.isEmpty()) {
            throw new BizException(PaymentError.PAY_RECONCILE_DIFF_STATE);
        }
        String clipped = text.length() > 1000 ? text.substring(0, 1000) : text;
        s.tx(st -> {
            DiffRow d = rec.lockDiff(diffId);
            if (d == null) {
                throw new BizException(PaymentError.PAY_RECONCILE_DIFF_NOT_FOUND);
            }
            if (rec.requestResolve(diffId, ignore ? "IGNORED" : "RESOLVED", clipped, operatorId, s.nowUtc()) == 0) {
                throw new BizException(PaymentError.PAY_RECONCILE_DIFF_STATE);
            }
            return null;
        });
        return diffView(rec.findDiff(diffId));
    }

    @Override
    public ReconcileDiffView approveDiffResolution(long diffId, boolean approved, long reviewerId) {
        s.tx(st -> {
            DiffRow d = rec.lockDiff(diffId);
            if (d == null) {
                throw new BizException(PaymentError.PAY_RECONCILE_DIFF_NOT_FOUND);
            }
            if (!"RESOLVING".equals(d.status)) {
                throw new BizException(PaymentError.PAY_RECONCILE_DIFF_STATE);
            }
            DualControl.requireReviewer(d.resolvedBy, reviewerId);
            LocalDateTime now = s.nowUtc();
            int n = approved
                    ? rec.review(diffId, d.proposedStatus, reviewerId, reviewerId, now, d.note, now)
                    : rec.review(diffId, "OPEN", null, reviewerId, null, "review rejected by " + reviewerId, now);
            if (n == 0) {
                throw new BizException(PaymentError.PAY_RECONCILE_DIFF_STATE);
            }
            return null;
        });
        return diffView(rec.findDiff(diffId));
    }

    @Override
    public DiffCounts counts() {
        return new DiffCounts(
                rec.countDiffs(null, null, "OPEN"),
                rec.countDiffs(null, null, "RESOLVING"),
                rec.countDiffs(null, null, "PENDING_NEXT_DAY"));
    }

    // ---------------------------------------------------------------- 视图与工具

    static ReconcileBatchView batchView(BatchRow b) {
        return new ReconcileBatchView(
                b.provider,
                b.settleDate,
                b.status,
                b.lineCount == null ? 0 : b.lineCount,
                b.diffCount == null ? 0 : b.diffCount,
                b.autoCount == null ? 0 : b.autoCount,
                b.failCode,
                PaymentMappings.instant(b.fetchedAt),
                PaymentMappings.instant(b.reconciledAt));
    }

    static ReconcileDiffView diffView(DiffRow d) {
        return new ReconcileDiffView(
                d.id,
                d.provider,
                d.bizDate,
                d.diffType,
                d.flowType,
                d.channelRef,
                d.balanceTxnId,
                d.flowNo,
                d.channelAmount == null ? null : PaymentMappings.money(d.channelAmount, d.currency),
                d.localAmount == null ? null : PaymentMappings.money(d.localAmount, d.currency),
                d.status,
                d.note,
                d.ownerId,
                PaymentMappings.instant(d.dueAt),
                d.proposedStatus,
                d.resolution,
                d.resolvedBy,
                d.approvedBy,
                PaymentMappings.instant(d.resolvedAt),
                PaymentMappings.instant(d.createdAt));
    }

    private static String flowTypeOf(LineRow l) {
        return switch (l.type) {
            case "CHARGE" -> "COLLECT";
            case "REFUND" -> "REFUND";
            case "DISPUTE" -> "DISPUTE";
            case "PAYOUT" -> "PAYOUT";
            default -> "ADJUSTMENT";
        };
    }

    private static BigDecimal abs(BigDecimal v) {
        return v == null ? null : v.abs();
    }

    private LocalDate today() {
        return LocalDate.ofInstant(s.now(), ZoneOffset.UTC);
    }
}
