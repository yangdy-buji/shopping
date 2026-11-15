package com.yuanyuan.payment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.payment.api.PaymentError;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 令牌与敏感值：payableToken / riskTicket 验签（common.paytoken.PayTokenSigner，变更 #60）、支付方式身份哈希、client_secret 加解密。
 * 密钥懒加载（SecurityKeys / SecretCipher），migrate 角色不需要。
 */
@Component
class PayTokens {

    private final ObjectProvider<PayTokenSigner> signers;
    private final ObjectProvider<SecurityKeys> keyProvider;
    private final ObjectProvider<SecretCipher> ciphers;

    PayTokens(
            ObjectProvider<PayTokenSigner> signers,
            ObjectProvider<SecurityKeys> keyProvider,
            ObjectProvider<SecretCipher> ciphers) {
        this.signers = signers;
        this.keyProvider = keyProvider;
        this.ciphers = ciphers;
    }

    /**
     * 验签并做读时判定：payDeadline 已过抛 PAY_DEADLINE_EXCEEDED（即使关单扫描失效也不会对超时订单扣款）。
     * 金额为 0 的令牌验签通过（零元单，变更 iteration-5 #781），由调用方区分：渠道支付拒绝、内部“无需支付”只收 0。
     */
    void verifyPayable(PayableToken t, Instant now) {
        if (t == null
                || t.parentOrderNo() == null
                || t.amount() == null
                || t.payDeadline() == null
                || t.amount().isNegative()
                || !signers.getObject().verify(t)) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        if (!now.isBefore(t.payDeadline())) {
            throw new BizException(PaymentError.PAY_DEADLINE_EXCEEDED);
        }
    }

    /** riskTicket：验签、未过期（5 分钟）、绑定父单号与 txnNo；支付方式身份不一致视为风控拒绝（对买家只给通用提示）。 */
    void verifyRisk(RiskTicket r, String parentOrderNo, String txnNo, String identity, Instant now) {
        if (r == null || !signers.getObject().verify(r) || r.expiresAt() == null || !now.isBefore(r.expiresAt())) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        if (!parentOrderNo.equals(r.parentOrderNo()) || !txnNo.equals(r.txnNo())) {
            throw new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        if (identity == null || !Hashes.constantTimeEquals(identity, r.paymentIdentity())) {
            throw new BizException(PaymentError.PAY_RISK_REJECTED);
        }
    }

    /** 支付方式身份：HMAC(hmac-key, "pmid:" + 渠道指纹)，64 位十六进制；交易据此限购、风控（不出现原始指纹）。 */
    String identity(String fingerprint) {
        return Hashes.hmacSha256Hex(keyProvider.getObject().hmacKey(), "pmid:" + fingerprint);
    }

    /**
     * 钱包订单的付款方绑定标识（PayPal custom_id，迭代 5 切片 5E）：HMAC(hmac-key, "wallet-bind:" + payerType + ":" + payerId) 前 32 位，
     * 不含个人信息；扣款前核对渠道订单属于该付款方（别人的已批准订单号不能拿来付本单）。
     */
    String walletBinding(String payerType, long payerId) {
        return "wb"
                + Hashes.hmacSha256Hex(keyProvider.getObject().hmacKey(), "wallet-bind:" + payerType + ":" + payerId)
                        .substring(0, 32);
    }

    String encrypt(String plain) {
        return plain == null
                ? null
                : Base64.getEncoder()
                        .encodeToString(ciphers.getObject().encrypt(plain.getBytes(StandardCharsets.UTF_8)));
    }

    String decrypt(String enc) {
        return enc == null
                ? null
                : new String(ciphers.getObject().decrypt(Base64.getDecoder().decode(enc)), StandardCharsets.UTF_8);
    }
}
