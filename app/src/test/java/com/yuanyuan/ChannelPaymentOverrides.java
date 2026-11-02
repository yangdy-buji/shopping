package com.yuanyuan;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 支付渠道的可控包装（测试用，以 @Primary 注册）：默认全部委托真实实现（stripe-mock），只在用例登记的 PaymentIntent 上覆盖渠道状态。
 * stripe-mock 无状态，retrieve 永远返回同一份样例，无法表达“买家放弃 3DS 停在 requires_action”“取消时恰好已成功”等渠道侧状态，
 * 这些状态由用例在这里注入；退款调用时记录当时是否有活动事务（钱货互锁：渠道调用不在数据库事务内）。
 */
public class ChannelPaymentOverrides implements ChannelPaymentApi {

    private final ChannelPaymentApi real;

    /** PaymentIntent → 查询结果（覆盖 stripe-mock 的固定样例）。 */
    public final Map<String, ChannelPaymentQueryResult> queries = new ConcurrentHashMap<>();

    /** PaymentIntent → 取消时执行的动作（可抛渠道错误、可改写之后的查询结果）；未登记的委托 stripe-mock。 */
    public final Map<String, Runnable> cancels = new ConcurrentHashMap<>();

    /** 退款：refundNo → 返回结果或抛错（未登记的委托 stripe-mock）。 */
    public final Map<String, Function<RefundCommandView, ChannelRefundResult>> refunds = new ConcurrentHashMap<>();

    /** 每次退款调用：(refundNo, attemptNo, 调用时是否有活动事务)。 */
    public final List<RefundCall> refundCalls = new CopyOnWriteArrayList<>();

    /** 渠道取消调用过的 PaymentIntent。 */
    public final List<String> canceled = new CopyOnWriteArrayList<>();

    public record RefundCall(String refundNo, String attemptNo, boolean inTransaction) {}

    public record RefundCommandView(String refundNo, String attemptNo) {}

    public ChannelPaymentOverrides(ChannelPaymentApi real) {
        this.real = real;
    }

    public void reset() {
        queries.clear();
        cancels.clear();
        refunds.clear();
        refundCalls.clear();
        canceled.clear();
    }

    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
        return real.createPayment(cmd);
    }

    @Override
    public PaymentMethodPreview inspectPaymentMethod(String provider, String confirmationToken) {
        return real.inspectPaymentMethod(provider, confirmationToken);
    }

    @Override
    public ChannelPaymentResult confirmPayment(ChannelConfirmCommand cmd) {
        return real.confirmPayment(cmd);
    }

    @Override
    public ChannelPaymentQueryResult queryPayment(String provider, String channelPaymentId) {
        ChannelPaymentQueryResult q = queries.get(channelPaymentId);
        return q != null ? q : real.queryPayment(provider, channelPaymentId);
    }

    @Override
    public void cancelPayment(String provider, String channelPaymentId) {
        canceled.add(channelPaymentId);
        Runnable hook = cancels.get(channelPaymentId);
        if (hook != null) {
            hook.run();
            return;
        }
        real.cancelPayment(provider, channelPaymentId);
    }

    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        refundCalls.add(new RefundCall(
                cmd.refundNo(), cmd.attemptNo(), TransactionSynchronizationManager.isActualTransactionActive()));
        Function<RefundCommandView, ChannelRefundResult> f = refunds.get(cmd.refundNo());
        return f != null ? f.apply(new RefundCommandView(cmd.refundNo(), cmd.attemptNo())) : real.refund(cmd);
    }

    @Override
    public ChannelRefundResult queryRefund(String provider, String channelRefundId) {
        return real.queryRefund(provider, channelRefundId);
    }

    @Override
    public List<ChannelEventView> listEvents(String provider, Instant since) {
        return real.listEvents(provider, since);
    }

    @Override
    public DisputeQueryResult queryDispute(String provider, String channelDisputeId) {
        return real.queryDispute(provider, channelDisputeId);
    }

    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        return real.submitDisputeEvidence(cmd);
    }

    @Override
    public DisputeQueryResult acceptDispute(String provider, String channelDisputeId) {
        return real.acceptDispute(provider, channelDisputeId);
    }

    /** 抛渠道错误的取消动作。 */
    public static Runnable failWith(BizException e, Runnable before) {
        return () -> {
            if (before != null) {
                before.run();
            }
            throw e;
        };
    }
}
