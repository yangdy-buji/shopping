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

    /** 退款：非空时所有退款请求由它应答（返回结果或抛渠道错误），为空委托 stripe-mock。 */
    public volatile Function<RefundCommandView, ChannelRefundResult> refund;

    /** 确认支付：非空时由它应答（可在返回前插入迟到的渠道事件），为空委托 stripe-mock。 */
    public volatile Function<ChannelConfirmCommand, ChannelPaymentResult> confirm;

    /** 每次退款调用：(refundNo, attemptNo, 调用时是否仍在某个事务的作用域内——事务同步在提交完成后才清除)。 */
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
        refund = null;
        confirm = null;
        refundCalls.clear();
        canceled.clear();
        settlement = null;
        sellerTransfer = null;
        sellerReversal = null;
        sellerAccountStatus = null;
        breakerOpen = false;
        confirmRejectedByBreaker = false;
        confirmUnknownResult = false;
        confirmCalls.set(0);
    }

    @Override
    public boolean supportsSellerApplyment(String provider) {
        return real.supportsSellerApplyment(provider);
    }

    @Override
    public String uploadApplymentImage(String provider, String fileName, byte[] content) {
        return real.uploadApplymentImage(provider, fileName, content);
    }

    @Override
    public ApplymentView submitApplyment(ApplymentCommand cmd) {
        return real.submitApplyment(cmd);
    }

    @Override
    public ApplymentView queryApplyment(String provider, String applymentNo) {
        return real.queryApplyment(provider, applymentNo);
    }

    @Override
    public boolean supportsSplitPayment(String provider) {
        return real.supportsSplitPayment(provider);
    }

    @Override
    public com.yuanyuan.common.Money splitFrozen(SplitKey split) {
        return real.splitFrozen(split);
    }

    @Override
    public SellerTransferResult subsidizeSplit(SplitKey split, String subsidyNo, com.yuanyuan.common.Money amount) {
        return real.subsidizeSplit(split, subsidyNo, amount);
    }

    @Override
    public SellerTransferResult settleSplit(SplitKey split, String settleNo, com.yuanyuan.common.Money platformShare) {
        return real.settleSplit(split, settleNo, platformShare);
    }

    @Override
    public SellerTransferResult giveBackSplit(
            SplitKey split, String settleNo, String returnNo, com.yuanyuan.common.Money amount) {
        return real.giveBackSplit(split, settleNo, returnNo, amount);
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
        confirmCalls.incrementAndGet();
        if (confirm != null) {
            return confirm.apply(cmd);
        }
        if (confirmRejectedByBreaker) {
            throw new com.yuanyuan.common.BizException(
                    com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE,
                    com.yuanyuan.common.i18n.MessageText.variant(
                            com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE,
                            "circuitOpen"),
                    Map.of(com.yuanyuan.channel.payment.api.ChannelPaymentError.NOT_SENT_DETAIL, true));
        }
        if (confirmUnknownResult) {
            throw new com.yuanyuan.common.BizException(
                    com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
        }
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
                cmd.refundNo(), cmd.attemptNo(), TransactionSynchronizationManager.isSynchronizationActive()));
        Function<RefundCommandView, ChannelRefundResult> f = refund;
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

    /** 渠道日结算明细：非空时由它应答（stripe-mock 的余额交易是固定样例，无法与本地数据对应），为空委托 stripe-mock。 */
    public volatile Function<java.time.LocalDate, SettlementBatchView> settlement;

    /** 绕过 {@link #settlement} 直接取真实渠道明细（PayPal 用例把今天的明细当作昨天的批次）。 */
    public SettlementBatchView realFetch(String provider, java.time.LocalDate day) {
        return real.fetchSettlement(provider, day);
    }

    @Override
    public SettlementBatchView fetchSettlement(String provider, java.time.LocalDate day) {
        Function<java.time.LocalDate, SettlementBatchView> f = settlement;
        return f != null ? f.apply(day) : real.fetchSettlement(provider, day);
    }

    // ---------- 迭代 5 切片 5E：渠道就绪、前端参数与 PayPal 钱包订单一律委托真实实现 ----------

    @Override
    public boolean isReady(String provider) {
        return real.isReady(provider);
    }

    /** 确认被熔断挡下（半开名额已满时的形态：isAccepting 为真，调用被拒）。 */
    public volatile boolean confirmRejectedByBreaker;

    /** 确认结果未知（超时）。 */
    public volatile boolean confirmUnknownResult;

    public final java.util.concurrent.atomic.AtomicInteger confirmCalls =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 模拟熔断打开：isAccepting 返回 false。 */
    public volatile boolean breakerOpen;

    @Override
    public boolean isAccepting(String provider) {
        return !breakerOpen && real.isAccepting(provider);
    }

    @Override
    public Map<String, String> clientConfig(String provider) {
        return real.clientConfig(provider);
    }

    @Override
    public WalletOrderView createWalletOrder(WalletOrderCommand cmd) {
        return real.createWalletOrder(cmd);
    }

    @Override
    public WalletOrderView queryWalletOrder(String provider, String channelOrderId) {
        return real.queryWalletOrder(provider, channelOrderId);
    }

    @Override
    public String ensureCustomer(String provider, String payerRef) {
        return real.ensureCustomer(provider, payerRef);
    }

    @Override
    public void detachPaymentMethod(String provider, String channelPaymentMethodId) {
        real.detachPaymentMethod(provider, channelPaymentMethodId);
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

    @Override
    public ChannelPaymentApi.ShippingUploadResult uploadShippingInfo(ChannelPaymentApi.ShippingUploadCommand cmd) {
        throw new UnsupportedOperationException("测试桩未实现：uploadShippingInfo");
    }

    // ---- 商家收款（iteration-5 #1068）：委托真实实现；用例可登记转账、撤回的结果 ----

    /** 非空时所有转给商家的请求由它应答。 */
    public volatile Function<SellerTransferCommand, SellerTransferResult> sellerTransfer;

    /** 非空时所有撤回由它应答。 */
    public volatile Function<SellerReversalCommand, SellerTransferResult> sellerReversal;

    /** 商家账户的状态；为空委托真实实现。 */
    public volatile String sellerAccountStatus;

    private SellerAccountView account(String id) {
        return new SellerAccountView(id, sellerAccountStatus, List.of());
    }

    @Override
    public boolean supportsSellerPayout(String provider) {
        return real.supportsSellerPayout(provider);
    }

    @Override
    public SellerAccountView createSellerAccount(SellerAccountCommand cmd) {
        return sellerAccountStatus != null ? account("acct_" + cmd.sellerRef()) : real.createSellerAccount(cmd);
    }

    @Override
    public String sellerOnboardingLink(String provider, String channelAccountId, String returnUrl, String refreshUrl) {
        return sellerAccountStatus != null
                ? "https://connect.stripe.test/" + channelAccountId
                : real.sellerOnboardingLink(provider, channelAccountId, returnUrl, refreshUrl);
    }

    @Override
    public SellerAccountView querySellerAccount(String provider, String channelAccountId) {
        return sellerAccountStatus != null
                ? account(channelAccountId)
                : real.querySellerAccount(provider, channelAccountId);
    }

    @Override
    public SellerTransferResult transferToSeller(SellerTransferCommand cmd) {
        return sellerTransfer != null ? sellerTransfer.apply(cmd) : real.transferToSeller(cmd);
    }

    @Override
    public SellerTransferResult reverseSellerTransfer(SellerReversalCommand cmd) {
        return sellerReversal != null ? sellerReversal.apply(cmd) : real.reverseSellerTransfer(cmd);
    }
}
