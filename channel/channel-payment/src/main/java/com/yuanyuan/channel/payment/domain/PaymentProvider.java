package com.yuanyuan.channel.payment.domain;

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
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 渠道 SPI（支付“渠道扩展：Provider SPI”）：每个渠道一个 Spring Bean，按 {@link #code()} 路由。一期只有 stripe；PayPal 为一期第二个渠道（后续切片）。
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

    /** 验签并解析；验签失败抛 CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID。 */
    ParsedWebhook parseWebhook(Map<String, String> headers, byte[] body);

    /**
     * @param event 标准化事件；不关心的事件类型为空（只落收件箱、不发布）
     */
    record ParsedWebhook(String channelEventId, String rawType, ChannelEventView event) {}
}
