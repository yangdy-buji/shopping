package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 出站渠道接口：按 provider 路由到 PaymentProvider（设计 ProviderRegistry）。不含业务规则、不写业务表。 */
@Service
class ChannelPaymentService implements ChannelPaymentApi {

    private final PaymentProviderRegistry providers;

    ChannelPaymentService(PaymentProviderRegistry providers) {
        this.providers = providers;
    }

    /** 按 code 取提供方（经接入包，平台 SPI 计划 M5；MC 起没有旧实现）。 */
    PaymentProvider provider(String code) {
        PaymentProvider p = providers.find(code);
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
    public String connectionOf(String provider, String objectType, String objectId) {
        try {
            return providers.connectionOf(provider, objectType, objectId);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public boolean isReady(String provider) {
        PaymentProvider p = providers.find(provider);
        return p != null && p.ready();
    }

    @Override
    public boolean isAccepting(String provider) {
        PaymentProvider p = providers.find(provider);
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

    @Override
    public ShippingUploadResult uploadShippingInfo(ShippingUploadCommand cmd) {
        return provider(cmd.provider()).uploadShippingInfo(cmd);
    }

    @Override
    public boolean supportsSellerPayout(String provider) {
        PaymentProvider p = providers.find(provider);
        return p != null && p.ready() && p.supportsSellerPayout();
    }

    @Override
    public SellerAccountView createSellerAccount(SellerAccountCommand cmd) {
        return provider(cmd.provider()).createSellerAccount(cmd);
    }

    @Override
    public String sellerOnboardingLink(String provider, String channelAccountId, String returnUrl, String refreshUrl) {
        return provider(provider).sellerOnboardingLink(channelAccountId, returnUrl, refreshUrl);
    }

    @Override
    public SellerAccountView querySellerAccount(String provider, String channelAccountId) {
        return provider(provider).querySellerAccount(channelAccountId);
    }

    @Override
    public SellerTransferResult transferToSeller(SellerTransferCommand cmd) {
        return provider(cmd.provider()).transferToSeller(cmd);
    }

    @Override
    public SellerTransferResult reverseSellerTransfer(SellerReversalCommand cmd) {
        return provider(cmd.provider()).reverseSellerTransfer(cmd);
    }

    @Override
    public boolean supportsSplitPayment(String provider) {
        PaymentProvider p = providers.find(provider);
        return p != null && p.ready() && p.supportsSplitPayment();
    }

    @Override
    public com.yuanyuan.common.Money splitFrozen(SplitKey split) {
        return provider(split.provider()).splitFrozen(split);
    }

    @Override
    public SellerTransferResult subsidizeSplit(SplitKey split, String subsidyNo, com.yuanyuan.common.Money amount) {
        return provider(split.provider()).subsidizeSplit(split, subsidyNo, amount);
    }

    @Override
    public SellerTransferResult settleSplit(SplitKey split, String settleNo, com.yuanyuan.common.Money platformShare) {
        return provider(split.provider()).settleSplit(split, settleNo, platformShare);
    }

    @Override
    public SellerTransferResult giveBackSplit(
            SplitKey split, String settleNo, String returnNo, com.yuanyuan.common.Money amount) {
        return provider(split.provider()).giveBackSplit(split, settleNo, returnNo, amount);
    }

    @Override
    public boolean supportsSellerApplyment(String provider) {
        PaymentProvider p = providers.find(provider);
        return p != null && p.ready() && p.supportsSellerApplyment();
    }

    @Override
    public String uploadApplymentImage(String provider, String fileName, byte[] content) {
        return provider(provider).uploadApplymentImage(fileName, content);
    }

    @Override
    public ApplymentView submitApplyment(ApplymentCommand cmd) {
        return provider(cmd.provider()).submitApplyment(cmd);
    }

    @Override
    public ApplymentView queryApplyment(String provider, String applymentNo) {
        return provider(provider).queryApplyment(applymentNo);
    }
}
