package com.yuanyuan.channel.open.domain;

import com.yuanyuan.channel.open.api.ChannelOpenError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

/**
 * 共享密钥 HMAC 验签（API 与鉴权规范 §10：外部客服工具“厂商提供的签名或共享密钥，时间窗 + 事件 ID 去重”）：
 * 请求头 {@code x-support-timestamp}（Unix 秒）与 {@code x-support-signature} = hex(HMAC-SHA256(secret, timestamp + "." + body))；
 * 时间戳与当前时间相差超过容忍窗口即拒绝（防重放，事件 ID 去重由收件箱完成）。密钥为空时一律拒绝。
 */
public final class SharedSecretSigner {

    public static final String TIMESTAMP_HEADER = "x-support-timestamp";
    public static final String SIGNATURE_HEADER = "x-support-signature";

    private final byte[] secret;
    private final Duration tolerance;

    public SharedSecretSigner(String secret, Duration tolerance) {
        this.secret = secret == null || secret.isBlank() ? null : secret.getBytes(StandardCharsets.UTF_8);
        this.tolerance = tolerance;
    }

    public void verify(Map<String, String> headers, byte[] body, Instant now) {
        if (secret == null) {
            throw invalid(MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "secretNotConfigured"));
        }
        String ts = headers == null ? null : headers.get(TIMESTAMP_HEADER);
        String sig = headers == null ? null : headers.get(SIGNATURE_HEADER);
        if (ts == null || sig == null) {
            throw invalid(MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "missingHeaders"));
        }
        Instant signedAt;
        try {
            signedAt = Instant.ofEpochSecond(Long.parseLong(ts.trim()));
        } catch (NumberFormatException | DateTimeException e) {
            // 非数字或超出 Instant 范围（如 17 位秒数）都按验签失败（400），不能冒成 500
            throw invalid(MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "badTimestamp"));
        }
        if (Duration.between(signedAt, now).abs().compareTo(tolerance) > 0) {
            throw invalid(
                    MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "timestampOutsideTolerance"));
        }
        String expected = sign(ts.trim(), body);
        if (!Hashes.constantTimeEquals(expected, sig.trim().toLowerCase(Locale.ROOT))) {
            throw invalid(MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "mismatch"));
        }
    }

    public String sign(String timestamp, byte[] body) {
        if (secret == null) {
            throw invalid(MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "secretNotConfigured"));
        }
        return Hashes.hmacSha256Hex(
                secret, timestamp + "." + new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8));
    }

    private static BizException invalid(MessageText why) {
        return new BizException(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, why);
    }
}
