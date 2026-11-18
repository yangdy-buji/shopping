package com.yuanyuan.plugin.supportstub;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.support.SupportReasons;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 通用桩协议的共享密钥 HMAC 验签（iteration-3 #133；从平台 {@code channel-open} 的 {@code domain.SharedSecretSigner} 移植，口径逐项不变）：请求头
 * {@code x-support-timestamp}（Unix 秒）与 {@code x-support-signature} = hex(HMAC-SHA256(secret, timestamp + "." + body))；时间戳与当前时间相差
 * 超过容忍窗口即拒绝（防重放，事件 id 去重由平台收件箱完成）；密钥为空一律拒绝；签名比对不区分大小写、按常量时间。
 *
 * <p>失败一律 {@code INVALID_REQUEST}（{@link SupportReasons#SIGNATURE_INVALID}），消息只给运维看（不含密钥与请求体）。
 */
final class SharedSecretSigner {

    static final String TIMESTAMP_HEADER = "x-support-timestamp";
    static final String SIGNATURE_HEADER = "x-support-signature";

    private final byte[] secret;
    private final Duration tolerance;

    SharedSecretSigner(String secret, Duration tolerance) {
        this.secret = secret == null || secret.isBlank() ? null : secret.getBytes(StandardCharsets.UTF_8);
        this.tolerance = tolerance;
    }

    void verify(Map<String, String> headers, byte[] body, Instant now) {
        if (secret == null) {
            throw invalid("support tool secret not configured");
        }
        String ts = headers == null ? null : headers.get(TIMESTAMP_HEADER);
        String sig = headers == null ? null : headers.get(SIGNATURE_HEADER);
        if (ts == null || sig == null) {
            throw invalid("missing signature headers");
        }
        Instant signedAt;
        try {
            signedAt = Instant.ofEpochSecond(Long.parseLong(ts.trim()));
        } catch (NumberFormatException | DateTimeException e) {
            // 非数字或超出 Instant 范围（如 17 位秒数）都按验签失败
            throw invalid("bad timestamp");
        }
        if (Duration.between(signedAt, now).abs().compareTo(tolerance) > 0) {
            throw invalid("timestamp outside tolerance");
        }
        byte[] expected = sign(ts.trim(), body).getBytes(StandardCharsets.UTF_8);
        byte[] actual = sig.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            throw invalid("signature mismatch");
        }
    }

    String sign(String timestamp, byte[] body) {
        if (secret == null) {
            throw invalid("support tool secret not configured");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] payload = (timestamp + "." + new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(mac.doFinal(payload));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static SpiException invalid(String why) {
        return SpiException.invalidRequest(SupportReasons.SIGNATURE_INVALID, why);
    }
}
