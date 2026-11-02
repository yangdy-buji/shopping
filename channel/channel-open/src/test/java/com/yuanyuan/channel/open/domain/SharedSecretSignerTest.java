package com.yuanyuan.channel.open.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SharedSecretSignerTest {

    private static final Instant NOW = Instant.parse("2026-11-02T00:00:00Z");
    private final SharedSecretSigner signer = new SharedSecretSigner("s3cret", Duration.ofMinutes(5));

    /** 回归（review-reverse）：超出 Instant 范围的时间戳修复前抛 DateTimeException（接口 500），应按验签失败处理（400）。 */
    @Test
    void outOfRangeTimestampIsASignatureFailure() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        String ts = "99999999999999999";
        assertThatThrownBy(() -> signer.verify(headers(ts, signer.sign(ts, body)), body, NOW))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "CHANNEL_OPEN_SIGNATURE_INVALID");
    }

    @Test
    void uppercaseHexSignatureIsAccepted() {
        byte[] body = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        String ts = String.valueOf(NOW.getEpochSecond());
        String sig = signer.sign(ts, body).toUpperCase();
        assertThatCode(() -> signer.verify(headers(ts, sig), body, NOW)).doesNotThrowAnyException();
    }

    /** HMAC 直接按原始字节计算：合法 UTF-8 负载的签名与“时间戳.正文”字符串口径一致（与外部工具约定不变）。 */
    @Test
    void signatureOverUtf8BodyMatchesStringForm() {
        byte[] body = "{\"name\":\"Café\"}".getBytes(StandardCharsets.UTF_8);
        String ts = "1700000000";
        assertThat(signer.sign(ts, body))
                .isEqualTo(com.yuanyuan.common.crypto.Hashes.hmacSha256Hex(
                        "s3cret".getBytes(StandardCharsets.UTF_8), ts + "." + "{\"name\":\"Café\"}"));
    }

    private static Map<String, String> headers(String ts, String sig) {
        return Map.of(SharedSecretSigner.TIMESTAMP_HEADER, ts, SharedSecretSigner.SIGNATURE_HEADER, sig);
    }
}
