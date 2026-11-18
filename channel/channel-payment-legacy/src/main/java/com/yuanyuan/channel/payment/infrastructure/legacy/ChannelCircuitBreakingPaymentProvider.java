package com.yuanyuan.channel.payment.infrastructure.legacy;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderView;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 支付渠道熔断（非功能与安全基线 §4，变更 iteration-5 #450）。逐个方法决定是否经过熔断：
 *
 * <ul>
 *   <li><b>经过（新请求）</b>：createPayment、inspect、confirm、refund、createWalletOrder、queryWalletOrder、ensureCustomer。
 *       打开时不发请求，抛 CHANNEL_PAYMENT_UNAVAILABLE，与渠道超时同一个错误：支付保持现状或转兜底，退款进 RefundEngine 的退避重发（同一 attemptNo）。
 *   <li><b>不经过（补偿与结果确认）</b>：queryPayment、queryRefund、listEvents、fetchSettlement、queryDispute。
 *       这些是解决“结果未知”的路径，渠道一恢复就要能查到；由任务按自己的节奏调用，也不计入失败率（批量查询不该决定买家能不能付款）。
 *   <li><b>不经过（低频人工或幂等收尾）</b>：cancelPayment、detachPaymentMethod、submitDisputeEvidence、acceptDispute。
 *       失败已有各自的处理，且不应被买家流量造成的打开状态挡住运营的截止时间操作。
 *   <li><b>webhook 入站</b>（parseWebhook）永远不经过；PayPal 的 verify-webhook-signature 在适配器内部调用，也不经过。
 * </ul>
 * 没有配置密钥（{@link #ready()} 为假）时不经过熔断：那是配置状态，不是渠道故障。
 */
final class ChannelCircuitBreakingPaymentProvider implements PaymentProvider {

    private final PaymentProvider delegate;
    private final ChannelCircuitBreaker breaker;

    ChannelCircuitBreakingPaymentProvider(PaymentProvider delegate, ChannelCircuitBreaker breaker) {
        this.delegate = delegate;
        this.breaker = breaker;
    }

    private <T> T guarded(Supplier<T> call) {
        return delegate.ready() ? breaker.call(call) : call.get();
    }

    @Override
    public boolean accepting() {
        return breaker.accepting();
    }

    @Override
    public String code() {
        return delegate.code();
    }

    @Override
    public boolean ready() {
        return delegate.ready();
    }

    @Override
    public Map<String, String> clientConfig() {
        return delegate.clientConfig();
    }

    // ---------- 新请求 ----------

    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
        return guarded(() -> delegate.createPayment(cmd));
    }

    @Override
    public PaymentMethodPreview inspect(String confirmationToken) {
        return guarded(() -> delegate.inspect(confirmationToken));
    }

    @Override
    public ChannelPaymentResult confirm(ChannelConfirmCommand cmd) {
        return guarded(() -> delegate.confirm(cmd));
    }

    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        return guarded(() -> delegate.refund(cmd));
    }

    @Override
    public WalletOrderView createWalletOrder(WalletOrderCommand cmd) {
        return guarded(() -> delegate.createWalletOrder(cmd));
    }

    @Override
    public WalletOrderView queryWalletOrder(String channelOrderId) {
        return guarded(() -> delegate.queryWalletOrder(channelOrderId));
    }

    @Override
    public String ensureCustomer(String payerRef) {
        return guarded(() -> delegate.ensureCustomer(payerRef));
    }

    // ---------- 补偿、人工操作、入站：不经过 ----------

    @Override
    public ChannelPaymentQueryResult queryPayment(String channelPaymentId) {
        return delegate.queryPayment(channelPaymentId);
    }

    @Override
    public void cancelPayment(String channelPaymentId) {
        delegate.cancelPayment(channelPaymentId);
    }

    @Override
    public ChannelRefundResult queryRefund(String channelRefundId) {
        return delegate.queryRefund(channelRefundId);
    }

    @Override
    public List<ChannelEventView> listEvents(Instant since) {
        return delegate.listEvents(since);
    }

    @Override
    public DisputeQueryResult queryDispute(String channelDisputeId) {
        return delegate.queryDispute(channelDisputeId);
    }

    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        return delegate.submitDisputeEvidence(cmd);
    }

    @Override
    public DisputeQueryResult acceptDispute(String channelDisputeId) {
        return delegate.acceptDispute(channelDisputeId);
    }

    @Override
    public SettlementBatchView fetchSettlement(LocalDate day) {
        return delegate.fetchSettlement(day);
    }

    @Override
    public void detachPaymentMethod(String channelPaymentMethodId) {
        delegate.detachPaymentMethod(channelPaymentMethodId);
    }

    @Override
    public ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        return delegate.parseWebhook(headers, body);
    }
}
