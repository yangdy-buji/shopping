package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 出站渠道接口：按 provider 路由到 PaymentProvider（设计 ProviderRegistry）。不含业务规则、不写业务表。 */
@Service
class ChannelPaymentService implements ChannelPaymentApi {

    private final Map<String, PaymentProvider> providers;

    ChannelPaymentService(List<PaymentProvider> providers) {
        this.providers = providers.stream().collect(Collectors.toMap(PaymentProvider::code, Function.identity()));
    }

    PaymentProvider provider(String code) {
        PaymentProvider p = code == null ? null : providers.get(code);
        if (p == null) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN);
        }
        return p;
    }

    @Override
    public ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd) {
        return provider(cmd.provider()).createPayment(cmd);
    }

    @Override
    public PaymentMethodPreview inspectPaymentMethod(String provider, String confirmationToken) {
        return provider(provider).inspect(confirmationToken);
    }

    @Override
    public ChannelPaymentResult confirmPayment(ChannelConfirmCommand cmd) {
        return provider(cmd.provider()).confirm(cmd);
    }

    @Override
    public ChannelPaymentQueryResult queryPayment(String provider, String channelPaymentId) {
        return provider(provider).queryPayment(channelPaymentId);
    }

    @Override
    public void cancelPayment(String provider, String channelPaymentId) {
        provider(provider).cancelPayment(channelPaymentId);
    }

    @Override
    public ChannelRefundResult refund(ChannelRefundCommand cmd) {
        return provider(cmd.provider()).refund(cmd);
    }

    @Override
    public ChannelRefundResult queryRefund(String provider, String channelRefundId) {
        return provider(provider).queryRefund(channelRefundId);
    }

    @Override
    public List<ChannelEventView> listEvents(String provider, Instant since) {
        return provider(provider).listEvents(since);
    }

    @Override
    public DisputeQueryResult queryDispute(String provider, String channelDisputeId) {
        return provider(provider).queryDispute(channelDisputeId);
    }

    @Override
    public DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        return provider(cmd.provider()).submitDisputeEvidence(cmd);
    }

    @Override
    public DisputeQueryResult acceptDispute(String provider, String channelDisputeId) {
        return provider(provider).acceptDispute(channelDisputeId);
    }

    @Override
    public SettlementBatchView fetchSettlement(String provider, LocalDate day) {
        return provider(provider).fetchSettlement(day);
    }

    @Override
    public String ensureCustomer(String provider, String payerRef) {
        return provider(provider).ensureCustomer(payerRef);
    }

    @Override
    public void detachPaymentMethod(String provider, String channelPaymentMethodId) {
        provider(provider).detachPaymentMethod(channelPaymentMethodId);
    }

    @Override
    public boolean isReady(String provider) {
        PaymentProvider p = provider == null ? null : providers.get(provider);
        return p != null && p.ready();
    }

    @Override
    public boolean isAccepting(String provider) {
        PaymentProvider p = provider == null ? null : providers.get(provider);
        return p == null || p.accepting();
    }

    @Override
    public Map<String, String> clientConfig(String provider) {
        return provider(provider).clientConfig();
    }

    @Override
    public WalletOrderView createWalletOrder(WalletOrderCommand cmd) {
        return provider(cmd.provider()).createWalletOrder(cmd);
    }

    @Override
    public WalletOrderView queryWalletOrder(String provider, String channelOrderId) {
        return provider(provider).queryWalletOrder(channelOrderId);
    }
}
