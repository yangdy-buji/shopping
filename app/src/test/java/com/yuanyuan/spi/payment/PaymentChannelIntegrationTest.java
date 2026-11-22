package com.yuanyuan.spi.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * 支付接入包经运行时调用的集成用例（平台 SPI 计划 M5；MC 删除旧实现后由原 {@code PaymentCutoverIntegrationTest} 留下与切换无关的两项）：
 * webhook 旧路径与按连接的新路径共用收件箱去重、错签名与未知连接拒绝；运行时熔断打开时异常带「没发出」。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PaymentChannelIntegrationTest extends PaymentPluginSupport {

    static final String STRIPE_WEBHOOK_SECRET = "whsec_test_local_only";

    @Test
    @Order(1)
    void webhookPathsShareTheInboxAndRejectBadSignatures() throws Exception {
        String eventId = "evt_cutover_" + System.nanoTime();
        String payload =
                "{\"id\":\"" + eventId + "\",\"object\":\"event\",\"type\":\"payment_intent.succeeded\",\"created\":"
                        + Instant.now().getEpochSecond()
                        + ",\"data\":{\"object\":{\"id\":\"pi_cutover_1\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
                        + "\"amount\":1000,\"amount_received\":1000,\"currency\":\"usd\"}}}";
        Map<String, String> headers = Map.of("stripe-signature", sign(payload));
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        assertThat(webhooks.receive("stripe", headers, body).status()).isEqualTo("PUBLISHED");
        assertThat(webhooks.receive("stripe", headers, body).status()).isEqualTo("DUPLICATE");
        // 新路径（按连接）同一事件：仍然去重
        assertThat(webhooks.receive("stripe", "stripe-vsmall", headers, body).status())
                .isEqualTo("DUPLICATE");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM payment_webhook_inbox WHERE provider = 'stripe' AND channel_event_id = :id")
                        .param("id", eventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 错签名拒绝
        Map<String, String> bad = Map.of("stripe-signature", "t=1,v1=deadbeef");
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                                BizException.class, () -> webhooks.receive("stripe", bad, body))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
        // 不存在的连接：按验签失败拒绝
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                                BizException.class, () -> webhooks.receive("stripe", "no-such-conn", headers, body))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
    }

    /** 运行时熔断打开：confirm 收到的异常带「没发出」，isAccepting 为 false；恢复后照常。 */
    @Test
    @Order(2)
    void circuitOpenCarriesNotSent() throws Exception {
        assertThat(channels.isAccepting("stripe")).isTrue();
        STRIPE.fault = h -> h.pathOnly().endsWith("/confirm") ? 503 : null;
        try {
            BizException rejected = null;
            for (int i = 0; i < 40 && rejected == null; i++) {
                try {
                    channels.confirmPayment(
                            new ChannelConfirmCommand("stripe", "TXNCUTF", "pi_cutover_f", "ctoken_123"));
                } catch (BizException e) {
                    assertThat(e.code()).isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
                    if (ChannelPaymentError.notSent(e)) {
                        rejected = e;
                    }
                }
            }
            assertThat(rejected)
                    .as("breaker opened and rejected before sending")
                    .isNotNull();
            assertThat(channels.isAccepting("stripe")).isFalse();
            int sent = STRIPE.hits().size();
            BizException again = org.junit.jupiter.api.Assertions.assertThrows(
                    BizException.class,
                    () -> channels.confirmPayment(
                            new ChannelConfirmCommand("stripe", "TXNCUTF", "pi_cutover_f", "ctoken_123")));
            assertThat(ChannelPaymentError.notSent(again)).isTrue();
            assertThat(STRIPE.hits()).as("打开时不发请求").hasSize(sent);
            // 补偿查询不经熔断
            assertThat(channels.queryPayment("stripe", "pi_cutover_f").channelPaymentId())
                    .isNotBlank();
        } finally {
            STRIPE.fault = null;
        }
        Thread.sleep(1300);
        for (int i = 0; i < 6; i++) {
            channels.createPayment(stripeCreate("TXNCUTG" + i));
        }
        assertThat(channels.isAccepting("stripe")).isTrue();
    }

    static ChannelCreatePaymentCommand stripeCreate(String txnNo) {
        return new ChannelCreatePaymentCommand(
                "stripe",
                txnNo,
                "PAY" + txnNo,
                Money.usd("10.00"),
                EnumSet.of(PaymentMethodType.CARD),
                null,
                null,
                null,
                null,
                null,
                "P" + txnNo,
                Map.of());
    }

    static String sign(String payload) throws Exception {
        long t = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(STRIPE_WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((t + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return "t=" + t + ",v1=" + sig;
    }
}
