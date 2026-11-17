package com.yuanyuan.spi.cutover;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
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
 * 新旧实现切换（平台 SPI 计划 M5 步骤 7）：一套实现发起、翻开关后由另一套完成，两个方向各走一遍；webhook 被另一套验签解析只发布一次；
 * 新路径熔断打开时异常带「没发出」。两套实现经同一录制代理访问 stripe-mock / paypal-mock（PayPal 模拟服务有真实状态，能看出跨实现的结果）。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PaymentCutoverIntegrationTest extends PaymentCutoverSupport {

    static final String STRIPE_WEBHOOK_SECRET = "whsec_test_local_only";

    String capturedPayPalOrder(String tag) throws Exception {
        var order = channels.createWalletOrder(new WalletOrderCommand(
                "paypal", "REQCUT" + tag, Money.usd("30.00"), "bind-cut", "Cutover", null, null));
        mockPost("/_mock/orders/" + order.channelOrderId() + "/approve?payer=cut" + tag);
        return order.channelOrderId();
    }

    @Test
    @Order(1)
    void legacyCreatedSpiRefunds() throws Exception {
        // PayPal：旧实现建单并扣款，翻到新实现后退款与查询
        useSpi(false);
        String order = capturedPayPalOrder("A");
        var paid = channels.confirmPayment(new ChannelConfirmCommand("paypal", "TXNCUTA", order, order));
        assertThat(paid.status()).isEqualTo(ChannelStatus.SUCCEEDED);
        String capture = channels.queryPayment("paypal", order).channelChargeId();
        useSpi(true);
        PAYPAL.clear();
        ChannelRefundResult r = channels.refund(new ChannelRefundCommand(
                "paypal", "ATTCUTA", "RCUTA", order, Money.usd("10.00"), "requested_by_customer", Map.of(), capture));
        assertThat(r.status()).isEqualTo(RefundChannelStatus.SUCCEEDED);
        assertThat(PAYPAL.hits())
                .filteredOn(h -> h.pathOnly().endsWith("/refund") && h.status() < 300)
                .singleElement()
                .satisfies(h -> assertThat(h.header("PayPal-Request-Id")).isEqualTo("ATTCUTA"));
        assertThat(channels.queryRefund("paypal", r.channelRefundId()).status())
                .isEqualTo(RefundChannelStatus.SUCCEEDED);
        // 重发同一退款尝试（结果未知后的重试）：同一 PayPal-Request-Id，渠道去重，不会退两次
        useSpi(false);
        ChannelRefundResult again = channels.refund(new ChannelRefundCommand(
                "paypal", "ATTCUTA", "RCUTA", order, Money.usd("10.00"), "requested_by_customer", Map.of(), capture));
        assertThat(again.channelRefundId()).isEqualTo(r.channelRefundId());

        // Stripe：旧实现建 PaymentIntent 并确认，新实现退款，Idempotency-Key = attemptNo
        var pi = channels.createPayment(stripeCreate("TXNCUTB"));
        channels.confirmPayment(new ChannelConfirmCommand("stripe", "TXNCUTB", pi.channelPaymentId(), "ctoken_123"));
        useSpi(true);
        STRIPE.clear();
        var sr = channels.refund(new ChannelRefundCommand(
                "stripe",
                "ATTCUTB",
                "RCUTB",
                pi.channelPaymentId(),
                Money.usd("1.00"),
                "requested_by_customer",
                Map.of()));
        assertThat(sr.channelRefundId()).isNotBlank();
        assertThat(STRIPE.hits()).singleElement().satisfies(h -> {
            assertThat(h.pathOnly()).isEqualTo("/v1/refunds");
            assertThat(h.header("Idempotency-Key")).isEqualTo("ATTCUTB");
        });
    }

    @Test
    @Order(2)
    void spiCreatedLegacyRefunds() throws Exception {
        useSpi(true);
        String order = capturedPayPalOrder("C");
        assertThat(channels.confirmPayment(new ChannelConfirmCommand("paypal", "TXNCUTC", order, order))
                        .status())
                .isEqualTo(ChannelStatus.SUCCEEDED);
        String capture = channels.queryPayment("paypal", order).channelChargeId();
        useSpi(false);
        ChannelRefundResult r = channels.refund(new ChannelRefundCommand(
                "paypal", "ATTCUTC", "RCUTC", order, Money.usd("30.00"), "requested_by_customer", Map.of(), capture));
        assertThat(r.status()).isEqualTo(RefundChannelStatus.SUCCEEDED);
        // 已全额退款：新实现再退也是 ALREADY_REFUNDED（不当作退款失败）
        useSpi(true);
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                                BizException.class,
                                () -> channels.refund(new ChannelRefundCommand(
                                        "paypal",
                                        "ATTCUTC2",
                                        "RCUTC2",
                                        order,
                                        Money.usd("1.00"),
                                        "requested_by_customer",
                                        Map.of(),
                                        capture)))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED.code());

        var pi = channels.createPayment(stripeCreate("TXNCUTD"));
        useSpi(false);
        STRIPE.clear();
        channels.refund(new ChannelRefundCommand(
                "stripe",
                "ATTCUTD",
                "RCUTD",
                pi.channelPaymentId(),
                Money.usd("1.00"),
                "requested_by_customer",
                Map.of()));
        assertThat(STRIPE.hits())
                .singleElement()
                .satisfies(h -> assertThat(h.header("Idempotency-Key")).isEqualTo("ATTCUTD"));
    }

    /** 在途：旧实现建单、买家批准，翻开关后由新实现 capture（同一订单、同一 PayPal-Request-Id 规则）。 */
    @Test
    @Order(3)
    void inflightPaymentIsCompletedByTheOtherImplementation() throws Exception {
        useSpi(false);
        String order = capturedPayPalOrder("E");
        useSpi(true);
        assertThat(channels.inspectPaymentMethod("paypal", order).fingerprint()).startsWith("paypal:");
        assertThat(channels.confirmPayment(new ChannelConfirmCommand("paypal", "TXNCUTE", order, order))
                        .status())
                .isEqualTo(ChannelStatus.SUCCEEDED);
        useSpi(false);
        // 旧实现重发同一 capture（同一 txnNo）：渠道按请求号返回首次结果
        assertThat(channels.confirmPayment(new ChannelConfirmCommand("paypal", "TXNCUTE", order, order))
                        .status())
                .isEqualTo(ChannelStatus.SUCCEEDED);
    }

    @Test
    @Order(4)
    void webhookParsedByOtherImplPublishesOnce() throws Exception {
        String eventId = "evt_cutover_" + System.nanoTime();
        String payload =
                "{\"id\":\"" + eventId + "\",\"object\":\"event\",\"type\":\"payment_intent.succeeded\",\"created\":"
                        + Instant.now().getEpochSecond()
                        + ",\"data\":{\"object\":{\"id\":\"pi_cutover_1\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
                        + "\"amount\":1000,\"amount_received\":1000,\"currency\":\"usd\"}}}";
        Map<String, String> headers = Map.of("stripe-signature", sign(payload));
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        useSpi(true);
        assertThat(webhooks.receive("stripe", headers, body).status()).isEqualTo("PUBLISHED");
        useSpi(false);
        assertThat(webhooks.receive("stripe", headers, body).status()).isEqualTo("DUPLICATE");
        useSpi(true);
        // 新路径（按连接）同一事件：仍然去重
        assertThat(webhooks.receive("stripe", "stripe-vsmall", headers, body).status())
                .isEqualTo("DUPLICATE");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM payment_webhook_inbox WHERE provider = 'stripe' AND channel_event_id = :id")
                        .param("id", eventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 错签名两套都拒绝
        Map<String, String> bad = Map.of("stripe-signature", "t=1,v1=deadbeef");
        for (boolean on : new boolean[] {true, false}) {
            useSpi(on);
            assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                                    BizException.class, () -> webhooks.receive("stripe", bad, body))
                            .code())
                    .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
        }
        // 不存在的连接：按验签失败拒绝
        useSpi(true);
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                                BizException.class, () -> webhooks.receive("stripe", "no-such-conn", headers, body))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
    }

    /** 新路径熔断打开：confirm 收到的异常带「没发出」，isAccepting 为 false；恢复后照常。 */
    @Test
    @Order(5)
    void circuitOpenCarriesNotSent() throws Exception {
        useSpi(true);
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
            // 旧实现的熔断互不影响
            useSpi(false);
            assertThat(channels.isAccepting("stripe")).isTrue();
            useSpi(true);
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
