package com.yuanyuan.common.paytoken;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 支付令牌签名（签发方与支付共用，迭代 2 设计变更 #60）：
 *
 * <ul>
 *   <li>派生密钥：{@code K = HMAC-SHA256(shop.security.hmac-key, "yuanyuan:paytoken:v1")}，与验证码、API Key 哈希等其他 HMAC 用途隔离
 *   <li>签名：{@code "v1." + base64url_nopad(HMAC-SHA256(K, 类型前缀 + canonicalPayload()))}，类型前缀 PayableToken 为 {@code "PAYABLE|"}、
 *       RiskTicket 为 {@code "RISK|"}，防止两种令牌互相冒用
 *   <li>验签：常量时间比较；签名缺失、版本不符一律失败
 * </ul>
 *
 * 只依赖 JDK；密钥按环境隔离，轮换时更换 hmac-key（令牌有效期最长为 payDeadline，轮换窗口内未付订单可重新 checkPayable 取新令牌）。
 */
public final class PayTokenSigner {

    private static final String ALG = "HmacSHA256";
    private static final String VERSION = "v1.";
    private static final byte[] DERIVE_LABEL = "yuanyuan:paytoken:v1".getBytes(StandardCharsets.UTF_8);

    private final byte[] key;

    private PayTokenSigner(byte[] key) {
        this.key = key;
    }

    /** @param hmacKey 应用 HMAC 密钥（SecurityKeys.hmacKey，≥ 32 字节） */
    public static PayTokenSigner fromHmacKey(byte[] hmacKey) {
        if (hmacKey == null || hmacKey.length < 32) {
            throw new IllegalArgumentException("hmac key must be at least 32 bytes");
        }
        return new PayTokenSigner(hmac(hmacKey, DERIVE_LABEL));
    }

    public String sign(PayableToken t) {
        return VERSION + b64(hmac(key, ("PAYABLE|" + t.canonicalPayload()).getBytes(StandardCharsets.UTF_8)));
    }

    public String sign(RiskTicket t) {
        return VERSION + b64(hmac(key, ("RISK|" + t.canonicalPayload()).getBytes(StandardCharsets.UTF_8)));
    }

    /** 返回带签名的副本（签发方使用）。 */
    public PayableToken signed(PayableToken t) {
        return new PayableToken(
                t.parentOrderNo(),
                t.payerType(),
                t.payerId(),
                t.amount(),
                t.bizType(),
                t.payDeadline(),
                t.issuedAt(),
                sign(t));
    }

    /** 返回带签名的副本（签发方使用）。 */
    public RiskTicket signed(RiskTicket t) {
        return new RiskTicket(
                t.parentOrderNo(),
                t.txnNo(),
                t.paymentIdentity(),
                t.decision(),
                t.reasonCode(),
                t.expiresAt(),
                sign(t));
    }

    public boolean verify(PayableToken t) {
        return t != null && matches(sign(t), t.signature());
    }

    public boolean verify(RiskTicket t) {
        return t != null && matches(sign(t), t.signature());
    }

    private static boolean matches(String expected, String actual) {
        if (actual == null || !actual.startsWith(VERSION)) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }

    private static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] hmac(byte[] k, byte[] data) {
        try {
            Mac mac = Mac.getInstance(ALG);
            mac.init(new SecretKeySpec(k, ALG));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
