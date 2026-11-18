package com.yuanyuan.spi.cutover;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderCommand;
import com.yuanyuan.channel.payment.api.PaymentWebhookApi.WebhookAck;
import com.yuanyuan.common.Money;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PayPal 线格式对比（平台 SPI 计划 M5 步骤 9）：同一组输入先走旧实现、再走接入包，比较发往 paypal-mock 的请求——方法、路径、PayPal-Request-Id、
 * JSON 体（渠道生成的订单号 / capture 号按出现顺序换成占位符后比较）。覆盖 OAuth 取 token、建单、查询、capture、退款、verify-webhook-signature
 * （原始请求体逐字节拼入）、Transaction Search。
 */
class PayPalWireParityTest extends PaymentCutoverSupport {

    static final JsonMapper JSON = JsonMapper.builder().build();

    record Wire(String method, String path, String requestId, JsonNode body) {}

    record Run(List<Wire> wires, List<RecordingProxy.Hit> oauth, List<RecordingProxy.Hit> verify, byte[] webhookBody) {}

    Run run(String tag) throws Exception {
        // 两套实现各自缓存 token：先作废 mock 侧全部 token，让两次都走「401 → 换 token → 重试」或「先换 token」；比较时去掉 401 与 OAuth 请求
        mockPost("/_mock/oauth/expire-tokens");
        PAYPAL.clear();
        var order = channels.createWalletOrder(new WalletOrderCommand(
                "paypal", "REQPARITY" + tag, Money.usd("25.00"), "bind-parity", "Parity order", null, null));
        mockPost("/_mock/orders/" + order.channelOrderId() + "/approve?payer=parity");
        channels.queryWalletOrder("paypal", order.channelOrderId());
        channels.confirmPayment(
                new ChannelConfirmCommand("paypal", "TXNPARITY" + tag, order.channelOrderId(), order.channelOrderId()));
        var q = channels.queryPayment("paypal", order.channelOrderId());
        channels.refund(new ChannelRefundCommand(
                "paypal",
                "ATTPARITY" + tag,
                "RPARITY" + tag,
                order.channelOrderId(),
                Money.usd("5.00"),
                "requested_by_customer",
                Map.of(),
                q.channelChargeId()));
        // 渠道投递的 capture 完成事件：取原始请求头与请求体，经平台 webhook 入口验签
        JsonNode delivery = null;
        for (JsonNode d : JSON.readTree(mockGet("/_mock/webhooks?full=1")).get("deliveries")) {
            if ("PAYMENT.CAPTURE.COMPLETED".equals(d.get("event_type").asString())
                    && d.get("body").asString().contains(q.channelChargeId())) {
                delivery = d;
            }
        }
        assertThat(delivery).as("capture webhook for %s", q.channelChargeId()).isNotNull();
        Map<String, String> headers = new LinkedHashMap<>();
        delivery.get("headers")
                .properties()
                .forEach(e -> headers.put(
                        e.getKey().toLowerCase(Locale.ROOT), e.getValue().asString()));
        byte[] raw = delivery.get("body").asString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        WebhookAck ack = webhooks.receive("paypal", headers, raw);
        assertThat(ack.status()).isIn("PUBLISHED", "DUPLICATE");
        channels.fetchSettlement("paypal", LocalDate.now(ZoneOffset.UTC));

        List<String> ids = new ArrayList<>(List.of(order.channelOrderId(), q.channelChargeId()));
        List<Wire> wires = new ArrayList<>();
        List<RecordingProxy.Hit> oauth = new ArrayList<>();
        List<RecordingProxy.Hit> verify = new ArrayList<>();
        for (RecordingProxy.Hit h : PAYPAL.hits()) {
            if (h.pathOnly().equals("/v1/oauth2/token")) {
                oauth.add(h);
                continue;
            }
            if (h.status() == 401) {
                continue;
            }
            if (h.pathOnly().equals("/v1/notifications/verify-webhook-signature")) {
                verify.add(h);
                continue;
            }
            String path = mask(h.path(), ids);
            wires.add(new Wire(
                    h.method(),
                    path,
                    h.header("PayPal-Request-Id") == null
                            ? null
                            : h.header("PayPal-Request-Id").replace(tag, "#"),
                    h.body().isBlank()
                            ? null
                            : JSON.readTree(mask(h.body(), ids).replace(tag, "#"))));
        }
        return new Run(wires, oauth, verify, raw);
    }

    static String mask(String s, List<String> ids) {
        String out = s;
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i) != null) {
                out = out.replace(ids.get(i), "{id" + i + "}");
            }
        }
        return out;
    }

    @Test
    void legacyAndPackageSendTheSameRequests() throws Exception {
        useSpi(false);
        Run legacy = run("RUNLEGACY");
        useSpi(true);
        Run spi = run("RUNSPI");
        assertThat(legacy.wires()).hasSizeGreaterThanOrEqualTo(6);
        assertThat(spi.wires()).containsExactlyElementsOf(legacy.wires());
        // 建单、capture、退款带平台给的幂等键
        assertThat(spi.wires()).extracting(Wire::requestId).contains("REQPARITY#", "TXNPARITY#", "ATTPARITY#");
        // OAuth：同样的 Basic 凭证与表单
        assertThat(spi.oauth()).isNotEmpty();
        for (Run r : List.of(legacy, spi)) {
            assertThat(r.oauth()).allSatisfy(h -> {
                assertThat(h.method()).isEqualTo("POST");
                assertThat(h.body()).isEqualTo("grant_type=client_credentials");
                assertThat(h.header("Authorization"))
                        .isEqualTo(legacy.oauth().getFirst().header("Authorization"));
            });
            // 验签请求：原始事件逐字节拼进 webhook_event，字段与顺序一致
            assertThat(r.verify()).hasSize(1);
            String body = r.verify().getFirst().body();
            assertThat(body).startsWith("{\"auth_algo\":").contains(",\"webhook_id\":\"" + WEBHOOK_ID + "\"");
            assertThat(body)
                    .endsWith(",\"webhook_event\":"
                            + new String(r.webhookBody(), java.nio.charset.StandardCharsets.UTF_8) + "}");
        }
    }
}
