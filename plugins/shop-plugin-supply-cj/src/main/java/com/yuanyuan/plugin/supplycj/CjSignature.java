package com.yuanyuan.plugin.supplycj;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** CJ webhook 签名：请求头 {@code sign} = Base64(HMAC-SHA256(原始请求体, 密钥 = 账号 openId 字符串))，常量时间比较。 */
final class CjSignature {

    private CjSignature() {}

    static String sign(byte[] body, String openId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(openId.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    static boolean valid(byte[] body, String openId, String header) {
        if (openId == null || openId.isBlank() || header == null || header.isBlank()) {
            return false;
        }
        byte[] expected = sign(body, openId).getBytes(StandardCharsets.US_ASCII);
        byte[] given = header.trim().getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, given);
    }
}
