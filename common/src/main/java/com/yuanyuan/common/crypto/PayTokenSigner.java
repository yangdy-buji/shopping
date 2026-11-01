package com.yuanyuan.common.crypto;

import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.RiskTicket;
import java.nio.charset.StandardCharsets;

/**
 * 应付令牌与风控票据的签名组件（common.paytoken 契约的签名实现，迭代 2 切片 3 / 4 共用）：交易签发、支付验签，
 * 对 {@code canonicalPayload()} 做 HMAC-SHA256（十六进制）。密钥从 {@code shop.security.hmac-key} 按用途派生（“paytoken|” 前缀），
 * 与验证码、API Key 哈希的用途隔离；按环境隔离、随 hmac-key 轮换。
 */
public class PayTokenSigner {

    private static final String PURPOSE = "paytoken|";

    private final byte[] key;

    public PayTokenSigner(byte[] hmacKey) {
        byte[] prefix = PURPOSE.getBytes(StandardCharsets.UTF_8);
        byte[] k = new byte[prefix.length + hmacKey.length];
        System.arraycopy(prefix, 0, k, 0, prefix.length);
        System.arraycopy(hmacKey, 0, k, prefix.length, hmacKey.length);
        this.key = k;
    }

    /** 返回带签名的令牌（入参的 signature 被忽略）。 */
    public PayableToken sign(PayableToken token) {
        PayableToken unsigned = new PayableToken(
                token.parentOrderNo(),
                token.payerType(),
                token.payerId(),
                token.amount(),
                token.bizType(),
                token.payDeadline(),
                token.issuedAt(),
                null);
        return new PayableToken(
                token.parentOrderNo(),
                token.payerType(),
                token.payerId(),
                token.amount(),
                token.bizType(),
                token.payDeadline(),
                token.issuedAt(),
                Hashes.hmacSha256Hex(key, "PT|" + unsigned.canonicalPayload()));
    }

    public boolean verify(PayableToken token) {
        return token != null
                && token.signature() != null
                && Hashes.constantTimeEquals(token.signature(), Hashes.hmacSha256Hex(key, "PT|" + token.canonicalPayload()));
    }

    public RiskTicket sign(RiskTicket ticket) {
        return new RiskTicket(
                ticket.parentOrderNo(),
                ticket.txnNo(),
                ticket.paymentIdentity(),
                ticket.decision(),
                ticket.reasonCode(),
                ticket.expiresAt(),
                Hashes.hmacSha256Hex(key, "RT|" + ticket.canonicalPayload()));
    }

    public boolean verify(RiskTicket ticket) {
        return ticket != null
                && ticket.signature() != null
                && Hashes.constantTimeEquals(ticket.signature(), Hashes.hmacSha256Hex(key, "RT|" + ticket.canonicalPayload()));
    }
}
