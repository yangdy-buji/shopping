package com.yuanyuan.plugin.logisticssf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.DeliveryTime;
import com.yuanyuan.spi.logistics.DeliveryTimeRequest;
import com.yuanyuan.spi.logistics.DeliveryTimeRequest.Place;
import com.yuanyuan.spi.logistics.ShippingCost;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 顺丰接入包的报文与解析（cn-#126）：进程内录制服务器，不访问顺丰。 */
class SfFlowTest {

    static final Instant NOW = Instant.parse("2026-12-24T02:00:00Z");
    static final Currency CNY = Currency.getInstance("CNY");
    static final DeliveryTimeRequest QUERY = new DeliveryTimeRequest(
            new Place("浙江省", "杭州市"),
            new Place("北京市", "北京市"),
            Instant.parse("2026-12-24T10:00:00Z"),
            new BigDecimal("35.27"));

    TaxStubServer server;
    final SfShippingProvider provider = new SfShippingProvider(Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void start() {
        server = new TaxStubServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    CallContext ctx(Map<String, String> extra) {
        Map<String, String> s = new HashMap<>(Map.of("base-url", server.baseUrl() + "/std/service"));
        s.putAll(extra);
        return TaxEngineProviderTck.callContext(
                Map.of("partnerId", "PARTNER1", "checkWord", "check+word", "monthlyCard", "CARD0"), s);
    }

    Optional<DeliveryTime> times(Map<String, String> extra) {
        return provider.deliveryTimes().orElseThrow().estimate(ctx(extra), QUERY);
    }

    Optional<ShippingCost> cost() {
        return provider.costs().orElseThrow().query(ctx(Map.of()), "SF", "SF1000000000001");
    }

    static Map<String, String> form(TaxStubServer.Request r) {
        return Arrays.stream(r.body().split("&"))
                .map(p -> p.split("=", 2))
                .collect(Collectors.toMap(p -> p[0], p -> URLDecoder.decode(p[1], StandardCharsets.UTF_8)));
    }

    @Test
    void signatureVariantsDiffer() {
        String standard = SfCodec.sign("{\"a\":\"中 文\"}", "1", "k", true);
        String simple = SfCodec.sign("{\"a\":\"中 文\"}", "1", "k", false);
        assertThat(standard).isNotEqualTo(simple).hasSize(24);
        // 没有需要编码的字符时两种算法相同
        assertThat(SfCodec.sign("abc", "1", "k", true)).isEqualTo(SfCodec.sign("abc", "1", "k", false));
    }

    @Test
    void deliveryTimeSendsCitiesAndPickupTimeInBeijing() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.TIMES));
        DeliveryTime t = times(Map.of()).orElseThrow();
        assertThat(t.carrierCode()).isEqualTo("SF");
        assertThat(t.earliest()).isEqualTo(Instant.parse("2026-12-26T10:00:00Z"));
        assertThat(t.latest()).isEqualTo(Instant.parse("2026-12-27T04:00:00Z"));

        Map<String, String> f = form(server.requests().getFirst());
        assertThat(f)
                .containsEntry("serviceCode", "EXP_RECE_QUERY_DELIVERTM")
                .containsEntry("partnerID", "PARTNER1")
                .containsEntry("timestamp", String.valueOf(NOW.toEpochMilli()));
        assertThat(f.get("msgDigest"))
                .isEqualTo(SfCodec.sign(f.get("msgData"), f.get("timestamp"), "check+word", false));
        JsonNode m = SfShippingProvider.JSON.readTree(f.get("msgData"));
        assertThat(m.path("consignedTime").asString()).isEqualTo("2026-12-24 18:00:00");
        assertThat(m.path("businessType").asString()).isEqualTo("2");
        assertThat(m.path("searchPrice").asString()).isEqualTo("0");
        assertThat(m.path("weight").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(m.path("srcAddress").path("province").asString()).isEqualTo("浙江省");
        assertThat(m.path("destAddress").path("province").asString()).isEqualTo("北京");
        assertThat(m.path("destAddress").path("city").asString()).isEqualTo("北京市");
    }

    @Test
    void standardSignatureAndProductAreConfigurable() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.TIMES));
        assertThat(times(Map.of("sign-type", "standard", "business-type", "1"))
                        .orElseThrow()
                        .latest())
                .isEqualTo(Instant.parse("2026-12-25T04:00:00Z"));
        Map<String, String> f = form(server.requests().getFirst());
        assertThat(f.get("msgDigest"))
                .isEqualTo(SfCodec.sign(f.get("msgData"), f.get("timestamp"), "check+word", true));
    }

    @Test
    void unknownProductOrTimeIsNoEstimate() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.TIMES));
        assertThat(times(Map.of("business-type", "5"))).isEmpty();
        server.respondWith(
                r -> SfFixtures.ok(
                        "{\"success\":\"true\",\"errorCode\":\"S0000\",\"msgData\":\"{\\\"deliverTmDto\\\":[{\\\"businessType\\\":\\\"2\\\",\\\"deliverTime\\\":\\\"待定\\\"}]}\"}"));
        assertThat(times(Map.of())).isEmpty();
        // 只有别的产品、沙箱的固定时间（早于揽收）都不算
        server.respondWith(
                r -> SfFixtures.ok(SfFixtures.TIMES.replace("\"businessType\":\"2\"", "\"businessType\":\"113\"")));
        assertThat(times(Map.of())).isEmpty();
        server.respondWith(r -> SfFixtures.ok(SfFixtures.TIMES.replace(
                "2026-12-26 18:00:00,2026-12-27 12:00:00", "2020-10-01 22:00:00,2020-10-01 22:00:00")));
        assertThat(times(Map.of())).isEmpty();
        server.respondWith(r -> SfFixtures.ok("{\"success\":true,\"errorCode\":\"S0000\",\"msgData\":null}"));
        assertThat(times(Map.of())).isEmpty();
    }

    @Test
    void costSumsFeesMinusDiscountsAndSkipsCollectedMoney() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.FEES));
        ShippingCost c = cost().orElseThrow();
        assertThat(c.total()).isEqualTo(Money.of("18.50", CNY));
        assertThat(c.chargedWeightOz()).isEqualByComparingTo("52.91");
        JsonNode m = SfShippingProvider.JSON.readTree(
                form(server.requests().getFirst()).get("msgData"));
        assertThat(m.path("trackingType").asString()).isEqualTo("2");
        assertThat(m.path("trackingNum").asString()).isEqualTo("SF1000000000001");

        // 优惠写成负数也是减；到付与代收货款不算我们的运费
        assertThat(
                        SfShippingProvider.total(
                                SfShippingProvider.JSON.readTree(
                                        "[{\"type\":\"1\",\"value\":15},{\"type\":\"126\",\"value\":-3},{\"type\":\"5\",\"value\":100},"
                                                + "{\"type\":\"14\",\"value\":\"0.5\"},{\"type\":\"7\",\"value\":9,\"paymentTypeCode\":\"2\"}]")))
                .isEqualByComparingTo("12.50");
    }

    @Test
    void notBilledYetIsEmpty() {
        for (String code : new String[] {"8148", "8149"}) {
            server.respondWith(r -> SfFixtures.ok(SfFixtures.error(code)));
            assertThat(cost()).as(code).isEmpty();
        }
        server.respondWith(
                r -> SfFixtures.ok(
                        "{\"success\":true,\"errorCode\":\"S0000\",\"msgData\":{\"waybillInfo\":{\"waybillNo\":\"SF1000000000001\"},\"waybillFeeList\":[]}}"));
        assertThat(cost()).as("no fee lines").isEmpty();
    }

    @Test
    void feesOfAnotherWaybillAreNotAccepted() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.FEES.replace("SF1000000000001", "SF2")));
        assertThat(catchThrowableOfType(SpiException.class, this::cost)).isNotNull();
    }

    @Test
    void errorsNeverEchoTheProvidersText() {
        server.respondWith(r -> SfFixtures.gateway("A1004"));
        SpiException gateway = catchThrowableOfType(SpiException.class, () -> times(Map.of()));
        assertThat(gateway.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(gateway.getMessage()).contains("A1004").doesNotContain("PARTNER");
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error("S0002")));
        assertThat(catchThrowableOfType(SpiException.class, () -> times(Map.of()))
                        .kind())
                .isEqualTo(SpiException.Kind.INVALID_REQUEST);
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error("S0003")));
        assertThat(catchThrowableOfType(SpiException.class, () -> times(Map.of()))
                        .kind())
                .isEqualTo(SpiException.Kind.RETRYABLE);
    }
}
