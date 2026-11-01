package com.yuanyuan.common.paytoken;

import java.time.Instant;

/**
 * 风控票据：交易 CheckoutApi.checkPaymentRisk 签发，ALLOW / CHALLENGE / BLOCK 都签发（结论写在票据内），有效期 5 分钟，
 * 绑定父单号、txnNo 与支付方式身份；支付 confirmPayment 验签并核对 txnNo 与支付方式身份后决定是否扣款。
 *
 * @param paymentIdentity 支付方式身份的哈希（卡与钱包为卡指纹，PayPal 为 payer id），不含明文卡信息
 * @param decision ALLOW / CHALLENGE / BLOCK
 * @param signature 对 {@link #canonicalPayload()} 的签名
 */
public record RiskTicket(
        String parentOrderNo,
        String txnNo,
        String paymentIdentity,
        String decision,
        String reasonCode,
        Instant expiresAt,
        String signature) {

    /** 签名规范化顺序：除 signature 外的字段按声明顺序以 “|” 连接（reasonCode 为空写空串），时间为 ISO-8601 UTC。签发与验签共用本方法。 */
    public String canonicalPayload() {
        return String.join(
                "|",
                parentOrderNo,
                txnNo,
                paymentIdentity,
                decision,
                reasonCode == null ? "" : reasonCode,
                expiresAt.toString());
    }
}
