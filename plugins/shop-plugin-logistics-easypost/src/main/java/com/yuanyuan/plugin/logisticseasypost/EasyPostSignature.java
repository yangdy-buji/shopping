package com.yuanyuan.plugin.logisticseasypost;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * EasyPost webhook v1 签名（官方 SDK validate_webhook）：X-Hmac-Signature = "hmac-sha256-hex=" + hex(HMAC-SHA256(NFKD(webhook_secret), 原始请求体))，
 * 常量时间比较。密钥为空时一律拒绝（与 Stripe 一致：未配置即不接收）。v2 签名（X-Hmac-Signature-V2 + X-Timestamp）未核实，未实现。
 * 从平台迁移前的 channel-logistics 原样搬来（平台 SPI 计划 M3）。
 */
final class EasyPostSignature {

    static final String HEADER = "x-hmac-signature";
    private static final String PREFIX = "hmac-sha256-hex=";

    private EasyPostSignature() {}

    static String sign(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            byte[] key = Normalizer.normalize(secret, Normalizer.Form.NFKD).getBytes(StandardCharsets.UTF_8);
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return PREFIX + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean verify(String secret, String header, byte[] body) {
        if (secret == null || secret.isBlank() || header == null || body == null) {
            return false;
        }
        String expected = sign(secret, body);
        String actual = header.trim();
        if (actual.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            actual = PREFIX + actual.substring(PREFIX.length()).toLowerCase(Locale.ROOT);
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }
}
