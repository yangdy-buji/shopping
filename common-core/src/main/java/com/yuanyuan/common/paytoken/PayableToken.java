package com.yuanyuan.common.paytoken;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 应付令牌：交易在提交订单（SubmitOrderView）或去支付校验（checkPayable）时签发；二期结算为保证金充值签发（bizType = SELLER_DEPOSIT）。
 * 支付 startPayment 验签后以其中金额为准，并校验 payDeadline 未过（读时判定，过期 PAY_DEADLINE_EXCEEDED）。
 *
 * @param bizType NORMAL / RENEWAL / SELLER_DEPOSIT
 * @param signature 对 {@link #canonicalPayload()} 的签名
 */
public record PayableToken(
        String parentOrderNo,
        PayerType payerType,
        long payerId,
        Money amount,
        String bizType,
        Instant payDeadline,
        Instant issuedAt,
        String signature) {

    /** 签名规范化顺序：除 signature 外的字段按声明顺序以 “|” 连接，金额为 plain string + 币种，时间为 ISO-8601 UTC。签发与验签共用本方法。 */
    public String canonicalPayload() {
        return String.join(
                "|",
                parentOrderNo,
                payerType.name(),
                Long.toString(payerId),
                amount.amount().toPlainString(),
                amount.currency().getCurrencyCode(),
                bizType,
                payDeadline.toString(),
                issuedAt.toString());
    }
}
