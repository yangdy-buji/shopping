package com.yuanyuan.plugin.supportstub;

import com.yuanyuan.spi.support.WebhookRequest;
import com.yuanyuan.spi.tck.support.SupportToolProviderTck;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** 通用桩通过客服工具契约 TCK（平台 SPI 计划 M2）：样本按通用 JSON 协议（iteration-3 #133）组装、按共享密钥签名。 */
class StubSupportToolProviderTckTest extends SupportToolProviderTck {

    static final String SECRET = "s3cret-tck";

    @Override
    protected Map<String, String> credentials() {
        return Map.of("secret", SECRET);
    }

    @Override
    protected Map<String, String> settings() {
        return Map.of("tolerance-seconds", "300");
    }

    @Override
    protected Duration tolerance() {
        return Duration.ofSeconds(300);
    }

    @Override
    protected WebhookRequest signedWebhook(Sample sample, Instant signedAt) {
        String body = switch (sample) {
            case TICKET_CREATED ->
                "{\"id\":\"evt-tck-1\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"" + TICKET_ID
                        + "\",\"customer_email\":\"" + CUSTOMER_EMAIL + "\"}}";
            case AGENT_MESSAGE ->
                "{\"id\":\"evt-tck-2\",\"type\":\"message.created\",\"ticket\":{\"id\":\"" + TICKET_ID
                        + "\"},\"message\":{\"id\":\"m1\",\"from_agent\":true}}";
            case UNKNOWN_TYPE ->
                "{\"id\":\"evt-tck-3\",\"type\":\"ticket.tagged\",\"ticket\":{\"id\":\"" + TICKET_ID + "\"}}";
            case EVENT_ID_TOO_LONG -> "{\"id\":\"" + "e".repeat(129) + "\",\"type\":\"ticket.created\"}";
            case TICKET_ID_TOO_LONG ->
                "{\"id\":\"evt-tck-4\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"" + "t".repeat(65) + "\"}}";
            case MESSAGE_ID_TOO_LONG ->
                "{\"id\":\"evt-tck-5\",\"type\":\"message.created\",\"ticket\":{\"id\":\"" + TICKET_ID
                        + "\"},\"message\":{\"id\":\"" + "m".repeat(41) + "\"}}";
            case MALFORMED -> "not json";
        };
        return signed(body, signedAt);
    }

    @Override
    protected WebhookRequest signedSidebar(String ticketId, Instant signedAt) {
        return signed("{\"ticket_id\":\"" + ticketId + "\",\"customer_email\":\"" + CUSTOMER_EMAIL + "\"}", signedAt);
    }

    static WebhookRequest signed(String body, Instant signedAt) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String ts = String.valueOf(signedAt.getEpochSecond());
        return new WebhookRequest(
                Map.of(
                        SharedSecretSigner.TIMESTAMP_HEADER,
                        ts,
                        SharedSecretSigner.SIGNATURE_HEADER,
                        new SharedSecretSigner(SECRET, Duration.ofSeconds(300)).sign(ts, bytes)),
                bytes);
    }
}
