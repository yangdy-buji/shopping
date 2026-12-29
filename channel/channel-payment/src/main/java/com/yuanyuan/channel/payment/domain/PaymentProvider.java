package com.yuanyuan.channel.payment.domain;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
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
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 渠道 SPI（支付“渠道扩展：Provider SPI”）：每个渠道一个实现，按 {@link #code()} 路由：stripe，以及迭代 5 切片 5E 的 paypal（Orders v2 直连）。
 * 平台 SPI 计划 M5 起唯一的实现是 {@code application.PaymentSpiAdapter}（经运行时调用支付接入包），由 {@code application.PaymentProviderRegistry} 按 code 取；
 * 旧实现（模块 channel-payment-legacy）与切换开关 {@code spi.cutover.payment} 已由 MC 删除，本接口留作模块内部端口。
 * 设计中的 SavedPaymentCapability.inspect / confirm 并入本接口（迭代 2 只做服务端确认），queryDispute / fetchSettlement 随后续迭代加入。
 */
public interface PaymentProvider {

    String code();

    ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd);

    PaymentMethodPreview inspect(String confirmationToken);

    ChannelPaymentResult confirm(ChannelConfirmCommand cmd);

    ChannelPaymentQueryResult queryPayment(String channelPaymentId);

    void cancelPayment(String channelPaymentId);

    ChannelRefundResult refund(ChannelRefundCommand cmd);

    ChannelRefundResult queryRefund(String channelRefundId);

    List<ChannelEventView> listEvents(Instant since);

    /** 拒付补查（迭代 4）。 */
    DisputeQueryResult queryDispute(String channelDisputeId);

    /** 提交（或暂存）拒付证据（迭代 4）。 */
    DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd);

    /** 接受拒付（迭代 4）。 */
    DisputeQueryResult acceptDispute(String channelDisputeId);

    /** 渠道日结算明细（切片 P A18）。 */
    SettlementBatchView fetchSettlement(LocalDate day);

    /** 确保付款方在渠道有 Customer（切片 P A28），返回 Customer ID。 */
    String ensureCustomer(String payerRef);

    /** 解除已保存的支付方式（切片 P A28）。 */
    void detachPaymentMethod(String channelPaymentMethodId);

    /** 密钥齐全、可以调用（迭代 5 切片 5E）。 */
    default boolean ready() {
        return true;
    }

    /** 当前是否接受新请求（熔断未打开，变更 iteration-5 #450）。只读，调用方在建立本地处理中状态前先看。 */
    default boolean accepting() {
        return true;
    }

    /** 前端组件的公开参数（迭代 5 切片 5E）。 */
    default Map<String, String> clientConfig() {
        return Map.of();
    }

    /** 钱包类渠道落单前建渠道订单（PayPal，迭代 5 切片 5E）。 */
    default ChannelPaymentApi.WalletOrderView createWalletOrder(ChannelPaymentApi.WalletOrderCommand cmd) {
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN);
    }

    /** 查询钱包订单（PayPal，迭代 5 切片 5E）。 */
    default ChannelPaymentApi.WalletOrderView queryWalletOrder(String channelOrderId) {
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_PROVIDER_UNKNOWN);
    }

    /** 小程序发货信息上传（cn-#36）；不支持的提供方返回 REJECTED（UNSUPPORTED）。 */
    default ChannelPaymentApi.ShippingUploadResult uploadShippingInfo(ChannelPaymentApi.ShippingUploadCommand cmd) {
        return new ChannelPaymentApi.ShippingUploadResult(
                "REJECTED", "UNSUPPORTED", "provider has no shipping info port");
    }

    // ---- 商家收款（iteration-5 #1068） ----

    boolean supportsSellerPayout();

    ChannelPaymentApi.SellerAccountView createSellerAccount(ChannelPaymentApi.SellerAccountCommand cmd);

    String sellerOnboardingLink(String channelAccountId, String returnUrl, String refreshUrl);

    ChannelPaymentApi.SellerAccountView querySellerAccount(String channelAccountId);

    ChannelPaymentApi.SellerTransferResult transferToSeller(ChannelPaymentApi.SellerTransferCommand cmd);

    ChannelPaymentApi.SellerTransferResult reverseSellerTransfer(ChannelPaymentApi.SellerReversalCommand cmd);

    boolean supportsSplitPayment();

    com.yuanyuan.common.Money splitFrozen(ChannelPaymentApi.SplitKey split);

    ChannelPaymentApi.SellerTransferResult subsidizeSplit(
            ChannelPaymentApi.SplitKey split, String subsidyNo, com.yuanyuan.common.Money amount);

    ChannelPaymentApi.SellerTransferResult settleSplit(
            ChannelPaymentApi.SplitKey split, String settleNo, com.yuanyuan.common.Money platformShare);

    ChannelPaymentApi.SellerTransferResult giveBackSplit(
            ChannelPaymentApi.SplitKey split, String settleNo, String returnNo, com.yuanyuan.common.Money amount);

    boolean supportsSellerApplyment();

    String uploadApplymentImage(String fileName, byte[] content);

    ChannelPaymentApi.ApplymentView submitApplyment(ChannelPaymentApi.ApplymentCommand cmd);

    ChannelPaymentApi.ApplymentView queryApplyment(String applymentNo);

    /** 验签并解析；验签失败抛 CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID。 */
    ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body);

    /**
     * 按连接验签并解析（统一入口 {@code /webhooks/payment/{code}/{connectionId}}，平台 SPI 计划 M5）。缺省忽略连接：旧实现只有一个账号，
     * 非默认连接的事件验签失败、渠道稍后重投。
     *
     * @param connectionId 连接 id；{@code null} 为默认连接（旧路径 /webhooks/stripe、/webhooks/paypal）
     */
    default ParsedWebhook parseWebhook(String connectionId, Map<String, String> headers, byte[] body) {
        return parseWebhook(headers, body);
    }

    /**
     * @param event 标准化事件；不关心的事件类型为空（只落收件箱、不发布）
     */
    /**
     * @param ackBody 渠道要求的应答正文（支付宝回 {@code success}，cn-#32）；为空时 web-hook 回 JSON 回执
     */
    record ParsedWebhook(String channelEventId, String rawType, ChannelEventView event, String ackBody) {

        public ParsedWebhook(String channelEventId, String rawType, ChannelEventView event) {
            this(channelEventId, rawType, event, null);
        }
    }
}
