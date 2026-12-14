package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 支付兜底逻辑（由 PaymentJobs 在 worker 角色调度；集成测试直接调用）。任务清单：
 * 支付兜底任务（支付“定时任务”；登记在专题“超时与定时任务”）：worker 角色，@SchedulerLock + 心跳。
 *
 * <ul>
 *   <li>payment.pending-txn-query（每分钟）：处理中超过 10 分钟、或已提交确认仍为 CREATED 超过 10 分钟的尝试主动查询（PendingTxnQueryJob）
 *   <li>payment.pending-refund-query（每分钟）：未拿到渠道退款 ID 超过 1 分钟的尝试按同一 attemptNo 重发；处理中超过 10 分钟的查询；创建超过 payment.refund.pending-alert-days 天仍处理中的登记“处理中过久”退款异常（PendingRefundQueryJob，M1）
 *   <li>payment.event-backfill（每小时）：listEvents 补拉最近 2 小时的渠道事件，按 event_id 去重处理（EventBackfillJob）
 *   <li>payment.channel-event-retry（每 5 分钟）：FAILED 与遗留 PENDING 的渠道事件重试，最多 10 次（ChannelEventRetryJob）
 * </ul>
 */
@Component
public class PaymentCompensation {

    private static final Logger log = LoggerFactory.getLogger(PaymentCompensation.class);
    /** 每次兜底处理的最大条数。 */
    static final int BATCH = 200;

    private final PaySupport s;
    private final PayTransactionMapper txns;
    private final RefundMapper refunds;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final RefundEngine refundEngine;
    private final ChannelEventProcessor events;
    private final ChannelRouter router;

    PaymentCompensation(
            PaySupport s,
            PayTransactionMapper txns,
            RefundMapper refunds,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            RefundEngine refundEngine,
            ChannelEventProcessor events,
            ChannelRouter router) {
        this.router = router;
        this.s = s;
        this.txns = txns;
        this.refunds = refunds;
        this.channels = channels;
        this.results = results;
        this.refundEngine = refundEngine;
        this.events = events;
    }

    /**
     * 处理中超时的尝试主动查询。逐条容错：任一条出错（渠道错误、数据异常）只记日志，不中断本批——查询按 id 排序取前 200 条，
     * 一条“毒丸”若中断整批，后面的尝试会永远轮不到。查询后仍处理中（如买家放弃的 3DS，Stripe 保持 requires_action）刷新 updated_at，
     * 让它排到队尾、按阈值间隔再查，避免最老的一批每分钟被反复查询而饿死较新的尝试。
     */
    public int queryStaleTxns(LocalDateTime before) {
        List<PayTransactionRow> stale = txns.findStale(before, BATCH);
        for (PayTransactionRow t : stale) {
            JobRound.item();
            try {
                if (t.channelPaymentId == null) {
                    results.cancel(t.txnNo);
                    continue;
                }
                queryOne(t);
            } catch (BizException e) {
                JobRound.itemFailed();
                log.warn("pending txn query {} failed: {}", t.txnNo, e.code());
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.error("pending txn query {} failed unexpectedly", t.txnNo, e);
            }
        }
        return stale.size();
    }

    /** 向渠道查一笔已建渠道单的尝试并按结果推进；仍处理中 / 未支付时刷新 updated_at 排到兜底查询队尾。 */
    void queryOne(PayTransactionRow t) {
        var query = channels.queryPayment(t.provider, t.channelPaymentId);
        PaymentResultProcessor.Outcome o = results.apply(t.txnNo, query);
        if (query.status() == com.yuanyuan.channel.payment.api.ChannelStatus.REQUIRES_ACTION) {
            results.actionRequired(t.txnNo);
        }
        if (o == PaymentResultProcessor.Outcome.PROCESSING || o == PaymentResultProcessor.Outcome.IGNORED) {
            s.tx(st -> txns.touchProcessing(t.id, s.nowUtc()));
        }
    }

    /** 没有服务端确认、等买家在前端完成的尝试（微信 JSAPI / 扫码 / App 参数包，cn-#31；支付宝跳转，cn-#32）：已建渠道单且未终结。 */
    static boolean awaitsBuyerOnFrontAction(PayTransactionRow t) {
        return t.channelPaymentId != null
                && java.util.Set.of("CREATED", "PROCESSING").contains(t.status)
                && java.util.Set.of("WECHAT_JSAPI", "QR_CODE", "APP_PARAMS", "REDIRECT_URL")
                        .contains(t.frontActionType);
    }

    /** 未提交的退款重发、处理中超时的退款查询；不登记“处理中过久”待办（见三参重载）。 */
    public int queryStaleRefunds(LocalDateTime unsubmittedBefore, LocalDateTime pendingBefore) {
        return queryStaleRefunds(unsubmittedBefore, pendingBefore, null, null);
    }

    /**
     * 未提交的退款重发、处理中超时的退款查询；逐条容错（同 {@link #queryStaleTxns}）。查询后仍处理中、创建早于 {@code alertBefore}
     * 的登记“处理中过久”待办（M1，{@code alertBefore} 为空不登记）。
     *
     * @param alertCode 待办上记录的原因码（如 PENDING_OVER_7D）
     */
    public int queryStaleRefunds(
            LocalDateTime unsubmittedBefore, LocalDateTime pendingBefore, LocalDateTime alertBefore, String alertCode) {
        List<RefundAttemptRow> stale = refunds.findStaleAttempts(unsubmittedBefore, pendingBefore, s.nowUtc(), BATCH);
        for (RefundAttemptRow a : stale) {
            JobRound.item();
            try {
                if (a.channelRefundId == null) {
                    refundEngine.submit(a.attemptNo);
                } else {
                    refundEngine.query(a.attemptNo);
                    if (alertBefore != null
                            && a.createdAt != null
                            && a.createdAt.isBefore(alertBefore)
                            && refundEngine.flagIfPendingTooLong(a.attemptNo, alertBefore, alertCode)) {
                        log.warn(
                                "refund {} attempt {} still pending at the channel ({})",
                                a.refundNo,
                                a.attemptNo,
                                alertCode);
                    }
                }
            } catch (BizException e) {
                JobRound.itemFailed();
                log.warn("pending refund {} failed: {}", a.attemptNo, e.code());
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.error("pending refund {} failed unexpectedly", a.attemptNo, e);
            }
        }
        return stale.size();
    }

    /** 补拉渠道事件并按 event_id 去重处理；单个事件入库失败不影响其余事件（下次补拉或 webhook 重投会再处理）。 */
    public int backfill(Duration window) {
        // 每个启用的渠道各拉一次（迭代 5 切片 5E：stripe 与 paypal）；某个渠道不可用不影响其他渠道
        List<ChannelEventView> list = new java.util.ArrayList<>();
        for (String provider : router.providers()) {
            JobRound.item();
            if (!channels.isReady(provider)) {
                continue;
            }
            try {
                list.addAll(channels.listEvents(provider, s.now().minus(window)));
            } catch (BizException e) {
                JobRound.itemFailed();
                log.warn("event backfill for {} failed: {}", provider, e.code());
            }
        }
        int fresh = 0;
        for (ChannelEventView v : list) {
            JobRound.item();
            try {
                if (events.process(ChannelEventProcessor.Data.of(v))) {
                    fresh++;
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.error("event backfill failed for channel event {}", v.eventId(), e);
            }
        }
        if (fresh > 0) {
            log.warn("event backfill picked up {} missed channel events", fresh);
        }
        return fresh;
    }

    public int retryEvents() {
        return events.retry(BATCH);
    }
}
