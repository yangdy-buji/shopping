package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.common.BizException;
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
 *   <li>payment.pending-refund-query（每分钟）：未拿到渠道退款 ID 超过 1 分钟的尝试按同一 attemptNo 重发；处理中超过 10 分钟的查询（PendingRefundQueryJob）
 *   <li>payment.event-backfill（每小时）：listEvents 补拉最近 2 小时的渠道事件，按 event_id 去重处理（EventBackfillJob）
 *   <li>payment.channel-event-retry（每 5 分钟）：FAILED 与遗留 PENDING 的渠道事件重试，最多 10 次（ChannelEventRetryJob）
 * </ul>
 */
@Component
public class PaymentCompensation {

    private static final Logger log = LoggerFactory.getLogger(PaymentCompensation.class);

    private final PaySupport s;
    private final PayTransactionMapper txns;
    private final RefundMapper refunds;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final RefundEngine refundEngine;
    private final ChannelEventProcessor events;

    PaymentCompensation(
            PaySupport s,
            PayTransactionMapper txns,
            RefundMapper refunds,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            RefundEngine refundEngine,
            ChannelEventProcessor events) {
        this.s = s;
        this.txns = txns;
        this.refunds = refunds;
        this.channels = channels;
        this.results = results;
        this.refundEngine = refundEngine;
        this.events = events;
    }

    public int queryStaleTxns(LocalDateTime before) {
        List<PayTransactionRow> stale = txns.findStale(before, 200);
        for (PayTransactionRow t : stale) {
            try {
                if (t.channelPaymentId == null) {
                    results.cancel(t.txnNo);
                } else {
                    results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
                }
            } catch (BizException e) {
                log.warn("pending txn query {} failed: {}", t.txnNo, e.code());
            }
        }
        return stale.size();
    }

    public int queryStaleRefunds(LocalDateTime unsubmittedBefore, LocalDateTime pendingBefore) {
        List<RefundAttemptRow> stale = refunds.findStaleAttempts(unsubmittedBefore, pendingBefore, 200);
        for (RefundAttemptRow a : stale) {
            try {
                if (a.channelRefundId == null) {
                    refundEngine.submit(a.attemptNo);
                } else {
                    refundEngine.query(a.attemptNo);
                }
            } catch (BizException e) {
                log.warn("pending refund {} failed: {}", a.attemptNo, e.code());
            }
        }
        return stale.size();
    }

    public int backfill(Duration window) {
        List<ChannelEventView> list =
                channels.listEvents(CheckoutPaymentService.PROVIDER, s.now().minus(window));
        int fresh = 0;
        for (ChannelEventView v : list) {
            if (events.process(ChannelEventProcessor.Data.of(v))) {
                fresh++;
            }
        }
        if (fresh > 0) {
            log.warn("event backfill picked up {} missed channel events", fresh);
        }
        return fresh;
    }

    public int retryEvents() {
        return events.retry(200);
    }
}
