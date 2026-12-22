package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.RefundExceptionAdminApi;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.RefundExceptionMapper;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundExceptionRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 退款异常待办（{@link RefundExceptionAdminApi}）。处理分两步，避免与渠道回执的自动关闭互相等锁：先在独立事务锁行、校验并标记已处理（重发时清零自动重发计数），
 * 提交后再执行推进——RESUBMIT 按原尝试号重发（渠道幂等；尝试建立超过 {@link RefundEngine#RESEND_WINDOW} 拒绝，见该常量），MARK_SUCCEEDED / MARK_FAILED 走与渠道回执相同的 {@link RefundEngine#apply}
 * （尝试已终结则不生效，条件更新保证只处理一次）。
 */
@Service
class RefundExceptionService implements RefundExceptionAdminApi {

    private static final Logger log = LoggerFactory.getLogger(RefundExceptionService.class);
    /** 人工核对为失败时记在退款单上的失败码。 */
    static final String MANUAL_FAILED = "MANUAL_FAILED";

    private final PaySupport s;
    private final RefundExceptionMapper exceptions;
    private final RefundMapper refunds;
    private final RefundEngine engine;

    RefundExceptionService(PaySupport s, RefundExceptionMapper exceptions, RefundMapper refunds, RefundEngine engine) {
        this.s = s;
        this.exceptions = exceptions;
        this.refunds = refunds;
        this.engine = engine;
    }

    @Override
    public PageResult<RefundExceptionView> listRefundExceptions(String status, PageQuery page) {
        PageQuery p = page == null ? new PageQuery(1, 20) : page;
        String st = status == null || status.isBlank() ? null : status.trim();
        List<RefundExceptionView> items = exceptions.search(st, p.size(), p.offset()).stream()
                .map(this::view)
                .toList();
        return PageResult.of(items, exceptions.count(st), p);
    }

    @Override
    public RefundExceptionView resolveRefundException(ResolveCommand cmd) {
        if (cmd == null || cmd.action() == null) {
            throw new BizException(PaymentError.PAY_REFUND_EXCEPTION_ACTION_INVALID);
        }
        String remark = cmd.remark() == null ? null : cmd.remark().strip();
        String attemptNo = s.tx(st -> {
            RefundExceptionRow e = exceptions.lock(cmd.exceptionId());
            if (e == null) {
                throw new BizException(PaymentError.PAY_REFUND_EXCEPTION_NOT_FOUND);
            }
            if (!"OPEN".equals(e.status)) {
                throw new BizException(PaymentError.PAY_REFUND_EXCEPTION_STATE);
            }
            if (!Type.valueOf(e.type).allowed().contains(cmd.action())) {
                throw new BizException(PaymentError.PAY_REFUND_EXCEPTION_ACTION_INVALID);
            }
            if (cmd.action() != Action.ACKNOWLEDGE) {
                // 推进类动作要求该尝试仍处理中（渠道结果已到达的，待办已被自动关闭，走不到这里）
                RefundAttemptRow a = e.attemptNo == null ? null : refunds.findAttempt(e.attemptNo);
                if (a == null || !"PROCESSING".equals(a.status)) {
                    throw new BizException(PaymentError.PAY_REFUND_EXCEPTION_STATE);
                }
                if (cmd.action() == Action.RESUBMIT && RefundEngine.resendWindowExpired(a.createdAt, s.nowUtc())) {
                    // 渠道幂等窗口已过，按原尝试号重发可能退两次：到渠道后台核对后标记成功 / 失败
                    throw new BizException(PaymentError.PAY_REFUND_RESUBMIT_WINDOW_EXPIRED);
                }
            }
            String text = remark == null || remark.length() <= 500 ? remark : remark.substring(0, 500);
            if (exceptions.resolve(e.id, e.version, cmd.action().name(), text, cmd.operatorId(), s.nowUtc()) == 0) {
                throw new BizException(PaymentError.PAY_REFUND_EXCEPTION_STATE);
            }
            if (cmd.action() == Action.RESUBMIT) {
                refunds.resetRetry(e.attemptNo, s.nowUtc());
            }
            return e.attemptNo;
        });
        log.info(
                "refund exception {} resolved by {}: action={} attempt={}",
                cmd.exceptionId(),
                cmd.operatorId(),
                cmd.action(),
                attemptNo);
        switch (cmd.action()) {
            case RESUBMIT -> s.afterCommit("refund resubmit " + attemptNo, () -> engine.submit(attemptNo));
            case MARK_SUCCEEDED -> engine.apply(attemptNo, null, RefundChannelStatus.SUCCEEDED, null);
            case MARK_FAILED -> engine.apply(attemptNo, null, RefundChannelStatus.FAILED, MANUAL_FAILED);
            case ACKNOWLEDGE -> {
                // 只登记（财务线下处理）
            }
        }
        return view(exceptions.find(cmd.exceptionId()));
    }

    private RefundExceptionView view(RefundExceptionRow e) {
        RefundOrderRow r = refunds.findByRefundNo(e.refundNo);
        boolean open = "OPEN".equals(e.status);
        Type type = Type.valueOf(e.type);
        // 与 resolveRefundException 同一判定：超过重发期限的不给“重新提交”
        boolean resendExpired = open
                && type.allowed().contains(Action.RESUBMIT)
                && e.attemptNo != null
                && resendExpired(refunds.findAttempt(e.attemptNo));
        List<Action> allowed = open
                ? type.allowed().stream()
                        .filter(a -> !(resendExpired && a == Action.RESUBMIT))
                        .sorted()
                        .toList()
                : List.of();
        return new RefundExceptionView(
                e.id,
                e.refundNo,
                e.attemptNo,
                type,
                e.failCode,
                PaymentMappings.money(e.amount, e.currency),
                r == null ? null : r.bizType,
                r == null ? null : r.bizNo,
                r == null ? null : r.payNo,
                r == null ? null : r.txnNo,
                r == null ? null : r.status,
                e.status,
                e.resolution,
                e.remark,
                e.resolvedBy,
                PaymentMappings.instant(e.resolvedAt),
                PaymentMappings.instant(e.createdAt),
                allowed,
                resendExpired);
    }

    private boolean resendExpired(RefundAttemptRow a) {
        return a != null && RefundEngine.resendWindowExpired(a.createdAt, s.nowUtc());
    }
}
