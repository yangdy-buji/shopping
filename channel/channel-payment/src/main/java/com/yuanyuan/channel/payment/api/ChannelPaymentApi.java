package com.yuanyuan.channel.payment.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 出站支付渠道接口（专题“系统交互”§2 ChannelPaymentApi；支付“渠道扩展：Provider SPI”）。只被 payment 模块调用（ArchUnit 守护）。
 * 渠道模块内部按 provider 路由到 PaymentProvider 实现（一期 stripe；paypal 为一期第二个渠道），所有写请求透传幂等键。
 * 金额只在与渠道交互的边界换算为最小货币单位。
 *
 * <p>迭代 2 范围：Stripe 卡、Apple Pay、Google Pay（先收集支付方式，服务端用 ConfirmationToken 确认）；开发期对接 stripe-mock。
 * 拒付查询、对账文件、买家不在场代扣、Connect 转账随后续迭代加入（设计中的 queryDispute / fetchSettlement / chargeOffSession / createTransfer 等）。
 */
public interface ChannelPaymentApi {

    /** 创建 PaymentIntent（自动确认方式，显式限定 payment_method_types；transfer_group = 父单号）。幂等键 txnNo。 */
    ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd);

    /** 服务端确认第一步：解析前端生成的确认令牌（Stripe ConfirmationToken），取卡指纹、品牌、尾号，不扣款。 */
    PaymentMethodPreview inspectPaymentMethod(String provider, String confirmationToken);

    /** 服务端确认第二步：用确认令牌确认；REQUIRES_ACTION 时由前端 handleNextAction 完成 3DS。幂等键 txnNo（+ confirmationToken）。 */
    ChannelPaymentResult confirmPayment(ChannelConfirmCommand cmd);

    ChannelPaymentQueryResult queryPayment(String provider, String channelPaymentId);

    /** 取消未终结的 PaymentIntent（关单 tryClose）；已成功时抛 CHANNEL_PAYMENT_STATE。 */
    void cancelPayment(String provider, String channelPaymentId);

    /** 退款：可能同步成功，也可能 PENDING 等 webhook。幂等键 attemptNo（每次渠道请求新建 refund_attempt）。 */
    ChannelRefundResult refund(ChannelRefundCommand cmd);

    /** 退款处理中超时的兜底查询（设计 ChannelPaymentApi 未列，PaymentProvider 有；变更 #19）。 */
    ChannelRefundResult queryRefund(String provider, String channelRefundId);

    /** 按渠道事件 API 补拉遗漏事件（每小时）。只返回标准化结果，不发布事件、不写收件箱；由 payment 按 eventId 去重处理。 */
    List<ChannelEventView> listEvents(String provider, Instant since);

    /** 拒付补查（设计 PaymentProvider.queryDispute；迭代 4 追加，变更 iteration-4 #40）。 */
    default DisputeQueryResult queryDispute(String provider, String channelDisputeId) {
        throw new UnsupportedOperationException("queryDispute");
    }

    /**
     * 提交拒付证据（Stripe POST /v1/disputes/{id}，submit = true）；只传运营复核后的文本证据，不含卡信息。迭代 4 追加。
     *
     * @return 提交后的渠道状态
     */
    default DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd) {
        throw new UnsupportedOperationException("submitDisputeEvidence");
    }

    /** 接受拒付（Stripe POST /v1/disputes/{id}/close），之后渠道发 charge.dispute.closed（lost）。迭代 4 追加。 */
    default DisputeQueryResult acceptDispute(String provider, String channelDisputeId) {
        throw new UnsupportedOperationException("acceptDispute");
    }

    /**
     * @param txnNo 支付尝试流水号，作 Idempotency-Key
     * @param allowedMethods 一期 CARD / APPLE_PAY / GOOGLE_PAY
     * @param channelCustomerId 保存卡或使用已保存的卡时必填，一期为空
     * @param transferGroup 父单号（资金与结算“一期预留”）
     * @param metadata 只放 pay_no、父单号等业务号，不放个人信息
     */
    record ChannelCreatePaymentCommand(
            String provider,
            String txnNo,
            String payNo,
            Money amount,
            Set<PaymentMethodType> allowedMethods,
            String channelCustomerId,
            String channelPaymentMethodId,
            SetupFutureUsage setupFutureUsage,
            CaptureMode captureMode,
            String statementDescriptor,
            String transferGroup,
            Map<String, String> metadata) {}

    record ChannelConfirmCommand(String provider, String txnNo, String channelPaymentId, String confirmationToken) {}

    /** frontAction：Stripe 为 CLIENT_SECRET（3DS 时前端 handleNextAction），跳转类渠道为 REDIRECT_URL。 */
    record ChannelPaymentResult(
            String channelPaymentId,
            ChannelStatus status,
            FrontAction frontAction,
            String channelFailCode,
            FailReason failReason) {}

    record ChannelPaymentQueryResult(
            String channelPaymentId,
            ChannelStatus status,
            Money amount,
            Money amountReceived,
            String channelChargeId,
            String balanceTxnId,
            String channelFailCode,
            FailReason failReason,
            PaymentMethodPreview paymentMethod) {}

    /** @param attemptNo Idempotency-Key，每次渠道请求新建 */
    record ChannelRefundCommand(
            String provider,
            String attemptNo,
            String refundNo,
            String channelPaymentId,
            Money amount,
            String reason,
            Map<String, String> metadata) {}

    record ChannelRefundResult(
            String channelRefundId, RefundChannelStatus status, Money amount, String channelFailCode) {}

    /** 前端动作。 */
    record FrontAction(Type type, String value) {
        public enum Type {
            CLIENT_SECRET,
            REDIRECT_URL,
            NONE
        }
    }

    /**
     * 支付方式预览（不含完整卡号）。
     *
     * @param fingerprint 支付方式身份：卡与钱包为卡指纹，PayPal 为 payer id；payment 写入尝试前做哈希
     */
    record PaymentMethodPreview(
            String channelPaymentMethodId,
            PaymentMethodType method,
            String fingerprint,
            String brand,
            String last4,
            Integer expMonth,
            Integer expYear,
            String country) {}

    /**
     * 拒付查询结果。
     *
     * @param status 渠道状态原文
     */
    record DisputeQueryResult(
            String channelDisputeId,
            String channelChargeId,
            String channelPaymentId,
            String status,
            Money amount,
            String reason,
            Instant evidenceDueBy,
            List<DisputeFundsView> funds) {}

    /**
     * 提交拒付证据。字段对应 Stripe dispute evidence 的文本字段；为空的不提交。
     *
     * @param idempotencyKey 幂等键（提交记录号）
     * @param fields 证据字段名 → 文本，如 product_description、shipping_tracking_number、uncategorized_text
     */
    record DisputeEvidenceCommand(
            String provider,
            String channelDisputeId,
            String idempotencyKey,
            Map<String, String> fields,
            boolean submit) {}

    /** 拒付的一笔渠道余额交易：amount 负 = 扣款、正 = 返还；fee 正 = 平台付出、负 = 退回。 */
    record DisputeFundsView(String balanceTxnId, Money amount, Money fee) {}

    /** 标准化渠道事件（与 ChannelPaymentEvent 同口径），供补拉使用。迭代 4 追加拒付与欺诈预警字段。 */
    record ChannelEventView(
            String provider,
            String eventId,
            StandardEventType type,
            String rawType,
            String channelPaymentId,
            String channelChargeId,
            String channelRefundId,
            String channelDisputeId,
            String balanceTxnId,
            Money amount,
            Money fee,
            String channelFailCode,
            FailReason failReason,
            Instant occurredAt,
            String disputeStatus,
            String disputeReason,
            Instant evidenceDueBy,
            String warningId,
            String fraudType,
            List<DisputeFundsView> disputeFunds) {

        /** 迭代 2 的构造器（无拒付字段），保持源码兼容。 */
        public ChannelEventView(
                String provider,
                String eventId,
                StandardEventType type,
                String rawType,
                String channelPaymentId,
                String channelChargeId,
                String channelRefundId,
                String channelDisputeId,
                String balanceTxnId,
                Money amount,
                Money fee,
                String channelFailCode,
                FailReason failReason,
                Instant occurredAt) {
            this(
                    provider,
                    eventId,
                    type,
                    rawType,
                    channelPaymentId,
                    channelChargeId,
                    channelRefundId,
                    channelDisputeId,
                    balanceTxnId,
                    amount,
                    fee,
                    channelFailCode,
                    failReason,
                    occurredAt,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of());
        }
    }
}
