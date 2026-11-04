package com.yuanyuan.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 短时签名令牌（迭代 5 切片 5A，变更 iteration-5 #7、#8）：{@code base64url(主题.过期秒) + "." + base64url(HMAC-SHA256 前 16 字节)}。
 * 用途前缀参与签名，不同用途的令牌互不通用。用于服务券动态核销码（用途 voucher-redeem，主题 = 券号）与查看凭证的二次验证
 * （用途 step-up:VIEW_CREDENTIAL，主题 = 用户 id）。令牌本身不加密，主题不得含个人信息。
 */
public final class SignedTokens {

    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();

    private SignedTokens() {}

    /** 签发：主题不得含 “.” 以外的分隔歧义（主题中的 “.” 允许，过期秒取最后一段）。 */
    public static String issue(byte[] key, String purpose, String subject, Instant expiresAt) {
        String payload = subject + "." + expiresAt.getEpochSecond();
        return ENC.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "."
                + ENC.encodeToString(sign(key, purpose, payload));
    }

    /** 校验签名与有效期，通过时返回主题。 */
    public static Optional<String> verify(byte[] key, String purpose, String token, Instant now) {
        if (token == null || token.isBlank() || token.length() > 512) {
            return Optional.empty();
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            return Optional.empty();
        }
        String payload;
        byte[] sig;
        try {
            payload = new String(DEC.decode(token.substring(0, dot)), StandardCharsets.UTF_8);
            sig = DEC.decode(token.substring(dot + 1));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (!java.security.MessageDigest.isEqual(sig, sign(key, purpose, payload))) {
            return Optional.empty();
        }
        int last = payload.lastIndexOf('.');
        if (last <= 0) {
            return Optional.empty();
        }
        long exp;
        try {
            exp = Long.parseLong(payload.substring(last + 1));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if (now.getEpochSecond() > exp) {
            return Optional.empty();
        }
        return Optional.of(payload.substring(0, last));
    }

    private static byte[] sign(byte[] key, String purpose, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] full = mac.doFinal((purpose + ":" + payload).getBytes(StandardCharsets.UTF_8));
            return Arrays.copyOf(full, 16);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
