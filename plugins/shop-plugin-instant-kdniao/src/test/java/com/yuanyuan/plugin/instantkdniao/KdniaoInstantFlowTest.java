package com.yuanyuan.plugin.instantkdniao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.instant.CallbackPort.Notice;
import com.yuanyuan.spi.instant.CancelInstantOrderRequest;
import com.yuanyuan.spi.instant.InstantDraft;
import com.yuanyuan.spi.instant.InstantOrderOutcome;
import com.yuanyuan.spi.instant.InstantQuoteRequest;
import com.yuanyuan.spi.instant.InstantReasons;
import com.yuanyuan.spi.instant.InstantStatus;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.instant.InstantProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 快递鸟即时配送的报文细节（接口文档 V20260409）：字段、签名、错误码与推送的各种状态。 */
class KdniaoInstantFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2027-01-01T04:00:00Z");

    private final TaxStubServer server = new TaxStubServer();
    private final KdniaoInstantProvider provider = new KdniaoInstantProvider(Clock.fixed(NOW, ZoneOffset.UTC));

    @AfterEach
    void stop() {
        server.close();
    }

    private CallContext ctx() {
        return AiModelProviderTck.callContext(
                Map.of("apiKey", "k"),
                Map.of(
                        "base-url",
                        server.baseUrl() + "/x",
                        "customer-code",
                        KdniaoInstantProviderTckTest.CUSTOMER_CODE,
                        "notify-url",
                        "https://example.test/cb"));
    }

    private Map<String, String> sentForm() {
        return KdniaoInstantCodec.parseForm(server.requests().getLast().body().getBytes(StandardCharsets.UTF_8));
    }

    private JsonNode sent() {
        return JSON.readTree(sentForm().get("requestData"));
    }

    @Test
    void orderCarriesBothPartiesInGcj02AndASignature() {
        server.respondWith(r -> KdniaoInstantProviderTckTest.ok("{\"kdnOrderCode\":\"K1\"}"));
        provider.deliveries().create(ctx(), InstantProviderTck.orderRequest("ID-1"));
        Map<String, String> form = sentForm();
        assertThat(form)
                .containsEntry("interfaceType", "2202")
                .containsEntry("customerCode", KdniaoInstantProviderTckTest.CUSTOMER_CODE)
                .containsEntry("dataSign", KdniaoInstantCodec.sign(form.get("requestData"), "k"))
                .doesNotContainKey("DataType");
        JsonNode b = sent();
        assertThat(b.path("orderCode").asString()).isEqualTo("ID-1");
        assertThat(b.path("intraCode").asString()).isEqualTo("SFTC");
        assertThat(b.path("storeBusinessType").asInt())
                .as("no store: personal business")
                .isEqualTo(2);
        assertThat(b.path("merchantCode").asString()).isEqualTo("merchantCode");
        assertThat(b.path("lbsType").asInt()).isEqualTo(2);
        assertThat(b.path("totalWeight").decimalValue()).isEqualByComparingTo("1.24");
        assertThat(b.path("totalVolume").decimalValue()).isEqualByComparingTo("6170");
        assertThat(b.path("goodsNum").asInt()).isEqualTo(2);
        assertThat(b.path("receiver").path("areaName").asString()).isEqualTo("余杭区");
        assertThat(b.path("receiver").path("longitude").decimalValue()).isEqualByComparingTo("120.02222");
        assertThat(b.path("receiver").path("mobile").asString()).isEqualTo(InstantProviderTck.RECEIVER_PHONE);
        assertThat(b.path("pickupCode").asString()).isEqualTo("1234");
        assertThat(b.path("notifyUrl").asString()).isEqualTo("https://example.test/cb");
    }

    @Test
    void storeAndAppointmentAreSentWhenGiven() {
        server.respondWith(r -> KdniaoInstantProviderTckTest.ok("[]"));
        InstantDraft d = InstantProviderTck.draft();
        provider.deliveries()
                .quote(
                        ctx(),
                        new InstantQuoteRequest(
                                new InstantDraft(
                                        d.from(), d.to(), d.items(), d.weightKg(), null, NOW.plusSeconds(3600), "S9"),
                                null));
        assertThat(sent().path("storeBusinessType").asInt()).isEqualTo(1);
        assertThat(sent().path("storeCode").asString()).isEqualTo("S9");
        assertThat(sent().path("appointmentTime").asString()).isEqualTo("2027-01-01 13:00:00");
        assertThat(sent().path("intraCode").asString()).as("default couriers").isEqualTo("SFTC,SS");
    }

    @Test
    void businessCodesMapToReasons() {
        for (Map.Entry<String, String> e : Map.of(
                        "2003", InstantReasons.NOT_ENABLED,
                        "2054", InstantReasons.STORE_NOT_APPROVED,
                        "2012", InstantReasons.OUT_OF_RANGE,
                        "2008", InstantReasons.OVERWEIGHT,
                        "2013", InstantReasons.NO_COURIER,
                        "2777", InstantReasons.OTHER)
                .entrySet()) {
            server.respondWith(r -> KdniaoInstantProviderTckTest.result(e.getKey(), "x"));
            assertThat(provider.deliveries().create(ctx(), InstantProviderTck.orderRequest("ID-1")))
                    .as(e.getKey())
                    .isInstanceOfSatisfying(
                            InstantOrderOutcome.Rejected.class,
                            r -> assertThat(r.reason()).isEqualTo(e.getValue()));
        }
        server.respondWith(r -> KdniaoInstantProviderTckTest.result("1001", "x"));
        SpiException bad = catchThrowableOfType(
                SpiException.class, () -> provider.deliveries().create(ctx(), InstantProviderTck.orderRequest("ID-1")));
        assertThat(bad.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
    }

    @Test
    void unclearCancelStaysUnclearWhenTheOrderCannotBeRead() {
        server.respondWith(r -> r.body().contains("interfaceType=2205")
                ? Response.json(500, "{}")
                : KdniaoInstantProviderTckTest.result("105", "系统异常"));
        var request = new CancelInstantOrderRequest(
                "K1", CancelInstantOrderRequest.By.BUYER, CancelInstantOrderRequest.Reason.NO_RIDER, null);
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.deliveries().cancel(ctx(), request));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        assertThat(provider.deliveries().previewCancel(ctx(), request).cancelled())
                .isFalse();
    }

    private Notice push(String json) {
        var parsed =
                provider.callbacks().orElseThrow().parse(ctx(), Map.of(), KdniaoInstantProviderTckTest.push(json, "k"));
        JsonNode ack = JSON.readTree(parsed.responseBody());
        assertThat(ack.path("resultCode").asInt()).isEqualTo(100);
        assertThat(ack.path("responseTime").asString()).isEqualTo("2027-01-01 12:00:00");
        assertThat(parsed.responseContentType()).isEqualTo("application/json");
        return parsed.notices().getFirst();
    }

    @Test
    void callbacksCoverFeesCancellationsAndFailures() {
        Notice fee = push(
                "{\"kdnOrderCode\":\"K1\",\"orderCode\":\"ID-1\",\"orderStatus\":206,\"actualTotalFee\":\"11.8\"}");
        assertThat(fee.order().status()).isNull();
        assertThat(fee.order().cost()).isEqualTo(Money.of("11.80", InstantProviderTck.CNY));
        assertThat(fee.occurredAt()).as("no request time").isEqualTo(NOW);

        Notice cancelled = push(
                "{\"kdnOrderCode\":\"K1\",\"orderStatus\":500,\"cancelCode\":70,\"cancelReason\":\"无人接单\",\"punishAmount\":2}");
        assertThat(cancelled.order().status()).isEqualTo(InstantStatus.CANCELLED);
        assertThat(cancelled.order().reason()).isEqualTo(InstantReasons.NO_COURIER);
        assertThat(cancelled.order().penalty()).isEqualTo(Money.of("2.00", InstantProviderTck.CNY));

        Notice failed = push("{\"kdnOrderCode\":\"K1\",\"orderStatus\":600,\"failCode\":2012,\"failReason\":\"太远\"}");
        assertThat(failed.order().status()).isEqualTo(InstantStatus.FAILED);
        assertThat(failed.order().reason()).isEqualTo(InstantReasons.OUT_OF_RANGE);

        assertThat(push("{\"orderStatus\":701,\"storeCode\":\"S9\"}").order())
                .as("store audit is not a delivery")
                .isNull();
    }

    @Test
    void reassignedRidersGiveDistinctEventsAndBaiduPositionsAreDropped() {
        String t = "{\"kdnOrderCode\":\"K1\",\"orderStatus\":%d,\"requestTime\":%d,\"courierInfo\":"
                + "{\"courierName\":\"甲\",\"lbsType\":1,\"longitude\":120.1,\"latitude\":30.2}}";
        List<String> ids = List.of(
                push(t.formatted(201, 1000L)).eventId(),
                push(t.formatted(100, 2000L)).eventId(),
                push(t.formatted(201, 3000L)).eventId());
        assertThat(ids).doesNotHaveDuplicates();
        assertThat(push(t.formatted(201, 1000L)).order().rider().point()).isNull();
    }
}
