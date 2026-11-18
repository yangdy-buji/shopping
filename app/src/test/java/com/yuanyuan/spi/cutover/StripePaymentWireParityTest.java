package com.yuanyuan.spi.cutover;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelConfirmCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.common.Money;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Stripe 线格式对比（平台 SPI 计划 M5 步骤 9）：同一组输入经 {@code ChannelPaymentApi} 先走旧实现、再走接入包，录制代理记下发往 stripe-mock 的请求，
 * 逐项比较方法、路径（含查询串）、Idempotency-Key、表单参数（含 expand[]、metadata[...]）。覆盖建 PaymentIntent、服务端确认（ConfirmationToken）、
 * 用已保存的卡确认、部分退款、提交拒付证据、Balance Transactions 翻页、建 Customer、detach。
 */
class StripePaymentWireParityTest extends PaymentCutoverSupport {

    record Wire(String method, String path, String idempotencyKey, List<String> form) {}

    List<Wire> run() {
        STRIPE.clear();
        var created = channels.createPayment(new ChannelCreatePaymentCommand(
                "stripe",
                "TXNPARITY1",
                "PAYPARITY1",
                Money.usd("12.34"),
                EnumSet.of(PaymentMethodType.CARD),
                "cus_123",
                "pm_123",
                null,
                null,
                null,
                "PPARITY1",
                Map.of("parent_order_no", "PPARITY1")));
        channels.confirmPayment(
                new ChannelConfirmCommand("stripe", "TXNPARITY1", created.channelPaymentId(), "ctoken_123"));
        channels.confirmPayment(new ChannelConfirmCommand("stripe", "TXNPARITY1", created.channelPaymentId(), null));
        channels.queryPayment("stripe", created.channelPaymentId());
        channels.refund(new ChannelRefundCommand(
                "stripe",
                "ATTPARITY1",
                "RPARITY1",
                created.channelPaymentId(),
                Money.usd("1.00"),
                "requested_by_customer",
                Map.of("parent_order_no", "PPARITY1")));
        channels.submitDisputeEvidence(new DisputeEvidenceCommand(
                "stripe",
                "dp_parity",
                "DEPARITY1",
                Map.of("uncategorized_text", "note", "shipping_tracking_number", "1Z999", "not_a_field", "x"),
                true));
        channels.fetchSettlement("stripe", LocalDate.now(ZoneOffset.UTC).minusDays(1));
        channels.ensureCustomer("stripe", "BUYER:parity");
        channels.detachPaymentMethod("stripe", "pm_card_visa");
        List<Wire> out = new ArrayList<>();
        String pi = created.channelPaymentId();
        for (RecordingProxy.Hit h : STRIPE.hits()) {
            // stripe-mock 每次给新的 PaymentIntent 号；SDK 给没带幂等键的 POST 自动生成 UUID 键（两套都是），比较时换成占位符
            String key = h.header("Idempotency-Key");
            if (key != null && key.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
                key = "<sdk-uuid>";
            }
            out.add(new Wire(
                    h.method(),
                    h.path().replace(pi, "{pi}"),
                    key,
                    form(h.body()).stream().map(f -> f.replace(pi, "{pi}")).toList()));
        }
        return out;
    }

    static List<String> form(String body) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        List<String> pairs = new ArrayList<>();
        for (String p : body.split("&")) {
            pairs.add(URLDecoder.decode(p, StandardCharsets.UTF_8));
        }
        pairs.sort(String::compareTo);
        return pairs;
    }

    @Test
    void legacyAndPackageSendTheSameRequests() {
        useSpi(false);
        List<Wire> legacy = run();
        useSpi(true);
        List<Wire> spi = run();
        assertThat(legacy).hasSize(9);
        assertThat(spi).containsExactlyElementsOf(legacy);
        // 抽查关键形态
        assertThat(spi.getFirst().form())
                .contains(
                        "allowed_payment_method_types[0]=card",
                        "transfer_group=PPARITY1",
                        "metadata[txn_no]=TXNPARITY1",
                        "metadata[parent_order_no]=PPARITY1");
        assertThat(spi.getFirst().idempotencyKey()).isEqualTo("TXNPARITY1");
        assertThat(spi.get(1).idempotencyKey()).startsWith("TXNPARITY1:").hasSize("TXNPARITY1:".length() + 16);
        assertThat(spi.get(2).idempotencyKey()).isEqualTo("TXNPARITY1:saved");
        assertThat(spi.get(3).path()).contains("expand");
        assertThat(spi.get(4).idempotencyKey()).isEqualTo("ATTPARITY1");
        assertThat(spi.get(5).idempotencyKey()).isEqualTo("DEPARITY1");
        assertThat(spi.get(5).form()).noneMatch(p -> p.contains("not_a_field"));
        assertThat(spi.get(7).idempotencyKey()).isEqualTo("cus:BUYER:parity");
        assertThat(spi.get(8).path()).endsWith("/detach");
    }
}
