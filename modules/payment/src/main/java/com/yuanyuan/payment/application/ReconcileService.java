package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.ReconcileAdminApi;
import com.yuanyuan.payment.domain.DualControl;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.BatchRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.DiffRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.LineRow;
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
 *
 * <p>本类管入口、查询与处置；逐行匹配与自动补单在 {@link ReconcileMatcher}，差异登记与复核在 {@link ReconcileDiffs}（iteration-5 #891）。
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
            CheckoutPaymentService.WECHATPAY_ECOMMERCE,
            CheckoutPaymentService.ALIPAY);

    static final Duration DUE = Duration.ofDays(2);

    static final String MATCHED_NEXT_DAY = "MATCHED_NEXT_DAY";

    private final PaySupport s;
    private final ReconcileMapper rec;
    private final ChannelPaymentApi channels;
    private final ReconcileMatcher matcher;
    private final ReconcileDiffs diffs;

    ReconcileService(
            PaySupport s,
            ReconcileMapper rec,
            ChannelPaymentApi channels,
            ReconcileMatcher matcher,
            ReconcileDiffs diffs) {
        this.s = s;
        this.rec = rec;
        this.channels = channels;
        this.matcher = matcher;
        this.diffs = diffs;
    }

    /** 一次对账的计数。 */
    static final class Tally {
        int diffs;
        int autos;
    }

    // ---------------------------------------------------------------- 对账

    /**
     * 渠道日对账（只对已结束的业务日）：登记批次，拉渠道结算明细，重写该批次明细与未处理差异，逐条与本地流水匹配（单条异常记差异，不中断整批），
     * 再补“只有本地有”的差异并复核以前的差异，最后记批次已对账。同一渠道同一天可重跑。
     */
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
                matcher.match(batch, l, paymentIntents.get(l.balanceTxnId), tally, matchedFlows);
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                // 单条异常不中断整批：记差异，留人工
                log.error("reconcile line {} failed: {}", l.balanceTxnId, e.toString());
                diffs.diff(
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
        diffs.localOnly(batch, tally);
        diffs.recheck(provider, day);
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

    static String flowTypeOf(LineRow l) {
        return switch (l.type) {
            case "CHARGE" -> "COLLECT";
            case "REFUND" -> "REFUND";
            case "DISPUTE" -> "DISPUTE";
            case "SELLER_TRANSFER" -> "SELLER_TRANSFER";
            case "PAYOUT" -> "PAYOUT";
            default -> "ADJUSTMENT";
        };
    }

    static BigDecimal abs(BigDecimal v) {
        return v == null ? null : v.abs();
    }

    private LocalDate today() {
        return LocalDate.ofInstant(s.now(), ZoneOffset.UTC);
    }
}
