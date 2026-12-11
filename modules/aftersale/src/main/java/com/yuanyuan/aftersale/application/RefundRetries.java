package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleRefundStatus;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.RefundView;
import com.yuanyuan.payment.api.RefundStatus;
import java.time.Duration;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 退款人工重试与卡单补偿（aftersale.compensate）：从 {@link RefundFlow} 拆出（iteration-5 #892）；发出与成功推进仍经 RefundFlow。 */
@Component
class RefundRetries {

    private static final Logger log = LoggerFactory.getLogger(RefundRetries.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final PaymentApi payment;
    private final RefundFlow refund;

    RefundRetries(AftersaleSupport s, AftersaleStore store, PaymentApi payment, RefundFlow refund) {
        this.s = s;
        this.store = store;
        this.payment = payment;
        this.refund = refund;
    }

    /** 已失败退款的重试：退款单号与重试前的 refund_status（支付拒绝时据此恢复）。 */
    private record RetryClaim(String refundNo, String previousStatus) {}

    /**
     * 人工重试：未发出的重新发出；已失败的转调支付重试（新建渠道尝试）。自己管理短事务，不依赖调用方事务
     * （占位不再与调用方的审计记录原子：支付拒绝时占位已回滚为原状态，审计随调用方事务回滚）。
     *
     * <p>事务边界（review 跟进 C，变更 iteration-4 #194）：先在独立新事务内锁售后单、置 PROCESSING 并提交（并发的第二次重试看到
     * PROCESSING 即幂等返回），再在事务与行锁之外调支付 retryRefund（其内部重开退款单并调渠道）；支付拒绝（暂停、超额等）或调用异常时
     * 用新事务把 refund_status 恢复为重试前的值并原样抛出，管理后台照旧同步看到错误。
     */
    void retry(String no, long operatorId) {
        Actor actor = Actor.platform(operatorId);
        // 用独立新事务占位：管理后台控制器为了与审计同事务会包一层事务，若加入它，行锁要等到整个请求结束才释放
        RetryClaim claim = s.txNew(st -> {
            Agg a = store.lock(no);
            if (a.status() != AftersaleStatus.REFUNDING) {
                throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
            }
            if (Boolean.TRUE.equals(a.o.disputeHold)) {
                throw new BizException(AftersaleError.AFTERSALE_DISPUTE_HOLD);
            }
            if (a.o.refundNo == null) {
                a.o.refundStatus = null;
                store.save(a.o);
                store.log(no, actor, AftersaleAction.REFUND_REQUESTED, null, null, "retry", null, false);
                s.afterCommit("dispatch refund " + no, () -> refund.dispatch(no));
                return null;
            }
            String rs = a.o.refundStatus;
            if (!AftersaleRefundStatus.FAILED.name().equals(rs)
                    && !AftersaleRefundStatus.OFFLINE_PENDING.name().equals(rs)) {
                return null; // 处理中或已成功：幂等
            }
            a.o.refundStatus = AftersaleRefundStatus.PROCESSING.name();
            store.save(a.o);
            // 记占位时间与操作人：占位后、调支付前进程退出时由 aftersale.compensate 判定卡单并补发（变更 iteration-4 #241）
            store.orders.markRefundRetry(no, s.nowUtc(), operatorId);
            store.log(no, actor, AftersaleAction.REFUND_REQUESTED, null, null, "retry " + a.o.refundNo, null, false);
            return new RetryClaim(a.o.refundNo, rs);
        });
        if (claim == null) {
            return;
        }
        try {
            // 挂起调用方（管理后台审计）事务：支付重开退款单自己提交，渠道请求不在调用方事务里发出
            s.outsideTx(st -> payment.retryRefund(claim.refundNo(), operatorId));
        } catch (RuntimeException e) {
            s.txNew(st -> {
                Agg a = store.lock(no);
                if (AftersaleRefundStatus.PROCESSING.name().equals(a.o.refundStatus)
                        && claim.refundNo().equals(a.o.refundNo)) {
                    a.o.refundStatus = claim.previousStatus();
                    store.save(a.o);
                    String code = e instanceof BizException b
                            ? b.code()
                            : e.getClass().getSimpleName();
                    store.log(no, actor, AftersaleAction.REFUND_FAILED, null, null, "retry " + code, null, false);
                }
                return null;
            });
            throw e;
        }
    }

    static final String RETRY_STUCK_KEY = "aftersale.refund-retry-stuck";

    static final Duration DEFAULT_RETRY_STUCK = Duration.ofMinutes(10);

    /**
     * 补偿卡在处理中的人工重试（aftersale.compensate，变更 iteration-4 #241，原 #198 剩余风险）：
     * refund_status = PROCESSING 且占位时间（refund_retry_at）超过阈值（sys_config {@link #RETRY_STUCK_KEY}，默认 10 分钟）的售后单，
     * 按支付侧退款单状态推进，见 {@link #reconcileStuckRetry}。每条独立处理，一条失败不影响其余。
     *
     * @return 处理的条数
     */
    int reconcileStuckRetries(int limit) {
        LocalDateTime before = s.nowUtc().minus(s.config.getDuration(RETRY_STUCK_KEY, DEFAULT_RETRY_STUCK));
        int n = 0;
        for (String no : store.orders.stuckRefundRetries(before, limit)) {
            try {
                reconcileStuckRetry(no, before);
                n++;
            } catch (RuntimeException e) {
                log.error("aftersale {} stuck refund retry reconcile failed: {}", no, e.toString());
            }
        }
        return n;
    }

    /**
     * 单条判定（不在数据库事务中）：
     * <ul>
     *   <li>支付侧已成功（含线下完成）→ 按 RefundSucceeded 推进到退款成功（事件稍后到达时幂等）；
     *   <li>支付侧处理中 → 重试已送达、渠道在途，只续期占位时间，等结果事件；
     *   <li>支付侧失败且完成时间晚于占位 → 重开后又失败（RefundFailed 未送达）：置退款失败，等人工；
     *   <li>支付侧失败且完成时间早于占位 → 重试没送到支付：续期后按同一退款单号补调 retryRefund（支付只对 FAILED 重开，重复调用幂等），
     *       支付拒绝（暂停、超额）时置退款失败。
     * </ul>
     */
    void reconcileStuckRetry(String no, LocalDateTime before) {
        OrderRow o = store.orders.find(no);
        if (!stuckRetry(o, before)) {
            return;
        }
        LocalDateTime claimedAt = o.refundRetryAt;
        RefundView v = s.outsideTx(st -> payment.queryRefund(o.refundNo));
        switch (v.status()) {
            case SUCCEEDED, OFFLINE_DONE -> succeededAtPayment(no, o.refundNo, v.status() == RefundStatus.OFFLINE_DONE);
            case PROCESSING -> touchRetry(no, claimedAt);
            case OFFLINE_PENDING ->
                settleRetry(no, claimedAt, AftersaleRefundStatus.OFFLINE_PENDING, "payment offline");
            case FAILED -> {
                LocalDateTime finished = AftersaleSupport.utc(v.finishedAt());
                if (finished != null && finished.isAfter(claimedAt)) {
                    settleRetry(no, claimedAt, AftersaleRefundStatus.FAILED, "retry failed at payment");
                } else {
                    redispatchRetry(no, o);
                }
            }
        }
    }

    private static boolean stuckRetry(OrderRow o, LocalDateTime before) {
        return o != null
                && AftersaleStatus.REFUNDING.name().equals(o.status)
                && AftersaleRefundStatus.PROCESSING.name().equals(o.refundStatus)
                && o.refundNo != null
                && !Boolean.TRUE.equals(o.disputeHold)
                && o.refundRetryAt != null
                && o.refundRetryAt.isBefore(before);
    }

    private void succeededAtPayment(String no, String refundNo, boolean offline) {
        log.warn("aftersale {} stuck refund retry already succeeded at payment, completing", no);
        s.txNew(st -> {
            refund.onSucceeded(no, refundNo, offline);
            return null;
        });
    }

    /** 锁行后确认仍是同一次占位（期间没有新的人工重试或结果事件），再执行 change。 */
    private boolean sameClaim(Agg a, LocalDateTime claimedAt) {
        return a.status() == AftersaleStatus.REFUNDING
                && AftersaleRefundStatus.PROCESSING.name().equals(a.o.refundStatus)
                && claimedAt.equals(a.o.refundRetryAt);
    }

    /** 续期占位时间（返回是否仍是同一次占位）。 */
    private boolean touchRetry(String no, LocalDateTime claimedAt) {
        return Boolean.TRUE.equals(s.txNew(st -> {
            Agg a = store.lock(no);
            if (!sameClaim(a, claimedAt)) {
                return false;
            }
            store.orders.markRefundRetry(no, s.nowUtc(), a.o.refundRetryBy == null ? 0L : a.o.refundRetryBy);
            return true;
        }));
    }

    private void settleRetry(String no, LocalDateTime claimedAt, AftersaleRefundStatus status, String content) {
        s.txNew(st -> {
            Agg a = store.lock(no);
            if (!sameClaim(a, claimedAt)) {
                return null;
            }
            a.o.refundStatus = status.name();
            store.save(a.o);
            store.log(no, Actor.SYSTEM, AftersaleAction.REFUND_FAILED, null, null, content, null, false);
            log.error("aftersale {} stuck refund retry settled as {}: {}", no, status, content);
            return null;
        });
    }

    private void redispatchRetry(String no, OrderRow o) {
        // 先续期：本次补调若又中断，等下一个阈值再判定（届时支付侧完成时间早于新的占位时间，会再补调）
        if (!touchRetry(no, o.refundRetryAt)) {
            return;
        }
        long operator = o.refundRetryBy == null ? 0L : o.refundRetryBy;
        log.warn("aftersale {} stuck refund retry never reached payment, re-sending retry of {}", no, o.refundNo);
        RefundView after;
        try {
            after = s.outsideTx(st -> payment.retryRefund(o.refundNo, operator));
        } catch (BizException e) {
            OrderRow cur = store.orders.find(no);
            if (cur != null && cur.refundRetryAt != null) {
                settleRetry(no, cur.refundRetryAt, AftersaleRefundStatus.FAILED, "retry " + e.code());
            }
            return;
        }
        if (after != null
                && (after.status() == RefundStatus.SUCCEEDED || after.status() == RefundStatus.OFFLINE_DONE)) {
            succeededAtPayment(no, o.refundNo, after.status() == RefundStatus.OFFLINE_DONE);
        }
    }
}
