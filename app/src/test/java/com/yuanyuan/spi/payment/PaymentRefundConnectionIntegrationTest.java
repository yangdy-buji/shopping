package com.yuanyuan.spi.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.api.RefundStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 退款回到原收款提供方与连接（平台 SPI 计划 M5 验收）：两个连接 {@code stripe-a}、{@code stripe-b} 各指向一个录制代理（都转发到同一个 stripe-mock）。
 *
 * <ol>
 *   <li>{@code vsmall.2c} 绑定 stripe-a 时下单并支付：请求只到 A，{@code pay_transaction.connection_id = stripe-a}
 *   <li>身份配置改为 stripe-b（经 {@code BizConfigRegistry} 刷新）后部分退款：A 收到 {@code POST /v1/refunds}，B 收不到任何请求；
 *       {@code refund_order.connection_id = stripe-a}
 *   <li>再下一单：走 stripe-b
 *   <li>PayPal 支付的单，身份的 providers 改为 [stripe] 后退款，仍发往 paypal-mock；此时收银台不再展示 PayPal
 * </ol>
 */
class PaymentRefundConnectionIntegrationTest extends PaymentPluginSupport {

    static final long BUYER = 5151L;
    static final RecordingProxy A = new RecordingProxy();
    static final RecordingProxy B = new RecordingProxy();
    static final String IDENTITY = "shop.biz.identities.[vsmall.2c].capabilities.payment.";

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry r) {
        PaymentPluginSupport.channels(r);
        A.target = STRIPE.target;
        B.target = STRIPE.target;
        for (String c : new String[] {"stripe-a", "stripe-b"}) {
            String p = "shop.biz.connections." + c + ".";
            r.add(p + "provider", () -> "stripe");
            r.add(p + "credentials.apiKey", () -> "env:shop.channel.stripe.apikey");
            r.add(p + "credentials.webhookSecret", () -> "env:shop.channel.stripe.webhooksecret");
            r.add(p + "settings.base-url", c.equals("stripe-a") ? A::url : B::url);
            r.add(p + "settings.max-network-retries", () -> "0");
        }
        r.add(IDENTITY + "settings.stripe.connection", () -> "stripe-a");
    }

    @Autowired
    PaymentApi payments;

    @Autowired
    PayTokenSigner signer;

    @Autowired
    BizConfigRegistry spiBizConfig;

    @Autowired
    ConfigurableEnvironment env;

    final Map<String, Object> overrides = new HashMap<>();

    void identity(String key, Object value) {
        overrides.put(IDENTITY + key, value);
        env.getPropertySources().remove("m5-identity");
        env.getPropertySources().addFirst(new MapPropertySource("m5-identity", Map.copyOf(overrides)));
        spiBizConfig.refresh();
    }

    @AfterEach
    void restore() {
        overrides.clear();
        env.getPropertySources().remove("m5-identity");
        spiBizConfig.refresh();
    }

    String connectionOf(String table, String column, String value) {
        return jdbc.sql("SELECT connection_id FROM " + table + " WHERE " + column + " = :v")
                .param("v", value)
                .query(String.class)
                .single();
    }

    PaymentStartView paidByCard(String amount) {
        String parent = "PCONN" + System.nanoTime();
        PayableToken token = signer.signed(new PayableToken(
                parent,
                PayerType.BUYER,
                BUYER,
                Money.usd(amount),
                "NORMAL",
                Instant.now().plus(Duration.ofMinutes(15)).truncatedTo(ChronoUnit.MILLIS),
                Instant.now().truncatedTo(ChronoUnit.MILLIS),
                null));
        PaymentStartView s = payments.startPayment(new PaymentApi.StartPaymentCommand(
                UUID.randomUUID().toString(),
                token,
                PaymentMethodType.CARD,
                null,
                false,
                "203.0.113.1",
                "sess-" + BUYER,
                "self.vsmall.2c",
                null,
                null,
                null));
        var preview = payments.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                BUYER, s.payNo(), s.txnNo(), "ctoken_123", null, "203.0.113.1", "sess-" + BUYER));
        RiskTicket t = signer.signed(new RiskTicket(
                parent,
                s.txnNo(),
                preview.paymentIdentity(),
                "ALLOW",
                null,
                Instant.now().plusSeconds(300),
                null));
        payments.confirmPayment(new PaymentApi.ConfirmPaymentCommand(
                BUYER, s.payNo(), s.txnNo(), "ctoken_123", t, "203.0.113.1", "sess-" + BUYER));
        // stripe-mock 的确认返回固定样例：真实结果由 webhook 推进（同 PaymentFlowIntegrationTest）
        String pi = jdbc.sql("SELECT channel_payment_id FROM pay_transaction WHERE txn_no = :t")
                .param("t", s.txnNo())
                .query(String.class)
                .single();
        long cents = Money.usd(amount).amount().movePointRight(2).longValueExact();
        String payload = "{\"id\":\"evt_conn_" + System.nanoTime() + "\",\"object\":\"event\",\"type\":"
                + "\"payment_intent.succeeded\",\"created\":" + Instant.now().getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"" + pi + "\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
                + "\"amount\":" + cents + ",\"amount_received\":" + cents + ",\"currency\":\"usd\","
                + "\"latest_charge\":\"ch_conn_" + System.nanoTime() + "\"}}}";
        try {
            webhooks.receive(
                    "stripe",
                    Map.of("stripe-signature", PaymentChannelIntegrationTest.sign(payload)),
                    payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(20))
                .until(() -> "PAID"
                        .equals(jdbc.sql("SELECT status FROM pay_order WHERE pay_no = :p")
                                .param("p", s.payNo())
                                .query(String.class)
                                .single()));
        return s;
    }

    @Test
    void refundGoesBackToTheOriginalConnection() {
        A.clear();
        B.clear();
        PaymentStartView first = paidByCard("40.00");
        assertThat(A.hits()).isNotEmpty();
        assertThat(B.hits())
                .as("stripe-b untouched while vsmall.2c is bound to stripe-a")
                .isEmpty();
        assertThat(connectionOf("pay_transaction", "txn_no", first.txnNo())).isEqualTo("stripe-a");

        identity("settings.stripe.connection", "stripe-b");
        A.clear();
        B.clear();
        PaymentApi.RefundView r = payments.refund(new PaymentApi.RefundRequestCommand(
                RefundBizType.AFTERSALE, "AS-" + UUID.randomUUID(), first.payNo(), null, Money.usd("5.00"), "return"));
        assertThat(r.status()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(A.hits()).anySatisfy(h -> {
            assertThat(h.method()).isEqualTo("POST");
            assertThat(h.pathOnly()).isEqualTo("/v1/refunds");
        });
        assertThat(B.hits())
                .as("the refund must not follow the new identity binding")
                .isEmpty();
        assertThat(connectionOf("refund_order", "refund_no", r.refundNo())).isEqualTo("stripe-a");

        A.clear();
        B.clear();
        PaymentStartView second = paidByCard("12.00");
        assertThat(B.hits()).isNotEmpty();
        assertThat(A.hits()).isEmpty();
        assertThat(connectionOf("pay_transaction", "txn_no", second.txnNo())).isEqualTo("stripe-b");
    }

    @Test
    void paypalRefundStaysOnPayPalAfterTheIdentityDropsIt() throws Exception {
        var order = channels.createWalletOrder(new WalletOrderCommand(
                "paypal", "REQCONN" + System.nanoTime(), Money.usd("20.00"), "bind-conn", "Conn", null, null));
        assertThat(order.connectionId()).isEqualTo("paypal-vsmall");
        mockPost("/_mock/orders/" + order.channelOrderId() + "/approve?payer=conn");
        var paid = channels.confirmPayment(new ChannelConfirmCommand(
                "paypal", "TXNCONN" + System.nanoTime(), order.channelOrderId(), order.channelOrderId()));
        assertThat(paid.connectionId()).isEqualTo("paypal-vsmall");
        String capture = channels.queryPayment("paypal", order.channelOrderId()).channelChargeId();
        assertThat(channels.connectionOf("paypal", "CHARGE", capture)).isEqualTo("paypal-vsmall");

        // 列表在 Spring 里按 0、1 为键合并：两个下标都写成 stripe，PayPal 不再在允许范围内
        identity("providers[0]", "stripe");
        identity("providers[1]", "stripe");
        assertThat(channels.isReady("paypal"))
                .as("checkout no longer offers PayPal")
                .isFalse();
        PAYPAL.clear();
        var r = channels.refund(new ChannelRefundCommand(
                "paypal",
                "ATTCONN" + System.nanoTime(),
                "RCONN",
                order.channelOrderId(),
                Money.usd("5.00"),
                "return",
                Map.of(),
                capture));
        assertThat(r.status()).isEqualTo(RefundChannelStatus.SUCCEEDED);
        assertThat(PAYPAL.hits()).anySatisfy(h -> assertThat(h.pathOnly()).endsWith("/refund"));
    }
}
