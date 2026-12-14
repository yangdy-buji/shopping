package com.yuanyuan.payment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 管理后台“支付与退款 · 退款异常”待办（review 跟进 B 资金正确性，变更 iteration-4 #183–#185）。调用方：web-admin（权限点 payment:refund:exception，
 * 审计由 web-admin 记录）。四类退款异常不会自动处理，在这里转人工：
 *
 * <ul>
 *   <li>{@link Type#FAILED_AFTER_SUCCEEDED}：渠道先报退款成功、之后又报失败（Stripe refund.failed，款未退到买家）。本地已记成功、已发
 *       RefundSucceeded、账本已记退款；自动冲回需要财务口径，一期只登记待办，财务线下处理（联系买家、重新退款或冲账）后标记已处理
 *   <li>{@link Type#RETRY_EXHAUSTED}：渠道不可用 / 限流 / 鉴权失败的自动重发超过上限，退款单保持处理中（预留不释放：请求可能已到达渠道）
 *   <li>{@link Type#CHANNEL_ALREADY_REFUNDED}：渠道报该笔已全额退款（charge_already_refunded），不当作失败释放可退额度，须到渠道后台核对
 *   <li>{@link Type#PENDING_TOO_LONG}：已提交渠道的退款一直处于处理中，超过运行参数 payment.refund.pending-alert-days（缺省 7 天）。
 *       兜底查询照常进行，渠道出结果后自动关闭；否则到渠道后台核对后标记成功 / 失败（全局 review 第二轮 M1）
 * </ul>
 */
public interface RefundExceptionAdminApi {

    /** @param status OPEN / RESOLVED，空 = 全部 */
    PageResult<RefundExceptionView> listRefundExceptions(String status, PageQuery page);

    /**
     * 处理一条待办（只处理 OPEN；动作须在该类型允许范围内）。RESUBMIT 按原尝试号（Idempotency-Key）重发，MARK_SUCCEEDED / MARK_FAILED 按核对结果
     * 推进退款单（与渠道回执同一路径：成功记流水并发 RefundSucceeded，失败释放预留并发 RefundFailed）；渠道调用与推进在登记提交后执行。
     *
     * @throws com.yuanyuan.common.BizException PAY_REFUND_EXCEPTION_NOT_FOUND / PAY_REFUND_EXCEPTION_STATE / PAY_REFUND_EXCEPTION_ACTION_INVALID
     */
    RefundExceptionView resolveRefundException(ResolveCommand cmd);

    enum Type {
        FAILED_AFTER_SUCCEEDED(Set.of(Action.ACKNOWLEDGE)),
        RETRY_EXHAUSTED(Set.of(Action.RESUBMIT, Action.MARK_SUCCEEDED, Action.MARK_FAILED)),
        CHANNEL_ALREADY_REFUNDED(Set.of(Action.MARK_SUCCEEDED, Action.MARK_FAILED)),
        PENDING_TOO_LONG(Set.of(Action.MARK_SUCCEEDED, Action.MARK_FAILED));

        private final Set<Action> allowed;

        Type(Set<Action> allowed) {
            this.allowed = allowed;
        }

        public Set<Action> allowed() {
            return allowed;
        }
    }

    /** ACKNOWLEDGE：已知悉并线下处理；RESUBMIT：按原尝试号重发；MARK_SUCCEEDED / MARK_FAILED：按渠道后台核对结果推进。 */
    enum Action {
        ACKNOWLEDGE,
        RESUBMIT,
        MARK_SUCCEEDED,
        MARK_FAILED
    }

    record ResolveCommand(long exceptionId, Action action, String remark, long operatorId) {}

    /**
     * @param status OPEN / RESOLVED
     * @param refundStatus 退款单当前状态（PROCESSING / SUCCEEDED / FAILED）
     * @param resolution 处理动作，或 AUTO（渠道结果到达后自动关闭）
     * @param allowedActions OPEN 时可执行的动作
     */
    record RefundExceptionView(
            long id,
            String refundNo,
            String attemptNo,
            Type type,
            String failCode,
            Money amount,
            String bizType,
            String bizNo,
            String payNo,
            String txnNo,
            String refundStatus,
            String status,
            String resolution,
            String remark,
            Long resolvedBy,
            Instant resolvedAt,
            Instant createdAt,
            List<Action> allowedActions) {}
}
