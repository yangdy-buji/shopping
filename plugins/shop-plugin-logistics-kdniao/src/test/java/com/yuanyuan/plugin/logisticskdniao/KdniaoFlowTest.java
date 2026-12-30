package com.yuanyuan.plugin.logisticskdniao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.NotificationKind;
import com.yuanyuan.spi.logistics.ParsedWebhook;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOptions;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.TrackStatus;
import com.yuanyuan.spi.logistics.TrackingHint;
import com.yuanyuan.spi.logistics.VoidStatus;
import com.yuanyuan.spi.tck.logistics.ShippingProviderTck;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 快递鸟接入包的流程测试（中国站 C3-3a，cn-#33）：进程内录制服务器按 RequestType 应答。 */
class KdniaoFlowTest {

    static final String KEY = KdniaoShippingProviderTckTest.API_KEY;

    TaxStubServer server;
    final KdniaoShippingProvider provider =
            new KdniaoShippingProvider(Clock.fixed(Instant.parse("2026-12-03T02:00:00Z"), ZoneOffset.UTC));
    final KdniaoShippingProviderTckTest parties = new KdniaoShippingProviderTckTest();

    @BeforeEach
    void start() {
        server = new TaxStubServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    CallContext ctx(Map<String, String> extra) {
        Map<String, String> s = new HashMap<>(Map.of(
                "base-url", server.baseUrl() + "/kdniao",
                "ebusiness-id", "1237100",
                "shipper-code", "SF",
                "month-code", "7550000000"));
        s.putAll(extra);
        return TaxEngineProviderTck.callContext(Map.of("apiKey", KEY), s);
    }

    static Map<String, String> form(TaxStubServer.Request r) {
        return KdniaoCodec.parseForm(r.body().getBytes(StandardCharsets.UTF_8));
    }

    static JsonNode data(TaxStubServer.Request r) {
        return KdniaoShippingProvider.JSON.readTree(form(r).get("RequestData"));
    }

    ShipmentDraft draft(ShipmentDirection direction) {
        ShipmentDraft d = ShippingProviderTck.draft();
        return new ShipmentDraft(
                parties.sender(), parties.recipient(), d.parcel(), direction, d.candidateServices(), d.options());
    }

    @Test
    void createSignsTheFormAndMapsTheDraft() {
        server.respondWith(r -> Response.json(KdniaoShippingProviderTckTest.ORDERED));
        ShipmentOutcome o = provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of()),
                        new CreateShipmentRequest(
                                "D20261203001#1", draft(ShipmentDirection.OUTBOUND), null, "PDF", "D20261203001"));
        var label = ((ShipmentOutcome.Purchased) o).label();
        assertThat(label.trackingNo()).isEqualTo("SF1000000000001");
        assertThat(label.providerShipmentId()).isEqualTo("SF:D20261203001-1:SF1000000000001");
        assertThat(label.labelUrl()).isEqualTo("kdniao:SF:D20261203001-1:SF1000000000001");
        assertThat(label.labelFormat()).isEqualTo("PDF");
        assertThat(label.postage().amount()).isZero();
        assertThat(label.postage().currency().getCurrencyCode()).isEqualTo("CNY");

        TaxStubServer.Request r = server.requests().getFirst();
        Map<String, String> f = form(r);
        assertThat(f)
                .containsEntry("RequestType", "1007")
                .containsEntry("EBusinessID", "1237100")
                .containsEntry("DataType", "2");
        assertThat(f.get("DataSign")).isEqualTo(KdniaoCodec.sign(f.get("RequestData"), KEY));
        JsonNode d = data(r);
        assertThat(d.path("OrderCode").asString()).isEqualTo("D20261203001-1");
        assertThat(d.path("ShipperCode").asString()).isEqualTo("SF");
        assertThat(d.path("PayType").asInt()).isEqualTo(3);
        assertThat(d.path("MonthCode").asString()).isEqualTo("7550000000");
        // 没配快件类型时缺省顺丰标快（cn-#116）
        assertThat(d.path("ExpType").asString()).isEqualTo("2");
        assertThat(d.path("Sender").path("ProvinceName").asString()).isEqualTo("广东省");
        assertThat(d.path("Sender").path("ExpAreaName").asString()).isEqualTo("龙华区");
        assertThat(d.path("Receiver").path("Name").asString()).isEqualTo("张三");
        assertThat(d.path("Receiver").path("Mobile").asString()).isEqualTo("13900000000");
        assertThat(d.path("Receiver").path("CityName").asString()).isEqualTo("杭州市");
        // 12 盎司 = 0.340 千克
        assertThat(d.path("Weight").decimalValue()).isEqualByComparingTo("0.340");
        assertThat(d.path("IsReturnPrintTemplate").asString()).isEqualTo("1");
        // 顺丰 PDF 面单模式；正向件不约取件
        assertThat(d.path("LogisticsRouteCode").asString()).isEqualTo("OPEN");
        assertThat(d.has("IsNotice")).isFalse();
        assertThat(d.has("StartDate")).isFalse();
    }

    @Test
    void returnLabelsSwapSenderAndReceiver() {
        server.respondWith(r -> Response.json(KdniaoShippingProviderTckTest.ORDERED));
        provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of()),
                        new CreateShipmentRequest("R1#1", draft(ShipmentDirection.RETURN), null, "PDF", "R1"));
        JsonNode d = data(server.requests().getFirst());
        assertThat(d.path("Sender").path("Name").asString()).isEqualTo("张三");
        assertThat(d.path("Receiver").path("Name").asString()).isEqualTo("仓库发货组");
        // 上门取件必须带时段：北京时间 10:00 下单，约当天 11:00–18:00
        assertThat(d.path("IsNotice").asInt()).isZero();
        assertThat(d.path("StartDate").asString()).isEqualTo("2026-12-03 11:00:00");
        assertThat(d.path("EndDate").asString()).isEqualTo("2026-12-03 18:00:00");
    }

    @Test
    void outboundLabelsBookAPickupOnlyWhenAsked() {
        server.respondWith(r -> Response.json(KdniaoShippingProviderTckTest.ORDERED));
        ShipmentDraft base = draft(ShipmentDirection.OUTBOUND);
        ShipmentDraft d = new ShipmentDraft(
                base.from(),
                base.to(),
                base.parcel(),
                base.direction(),
                base.candidateServices(),
                new ShipmentOptions(false, null, null, false, null, true));
        provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of()), new CreateShipmentRequest("D20261203003#1", d, null, "PDF", "D20261203003"));
        JsonNode sent = data(server.requests().getFirst());
        // 收发件人不对调，只加通知与时段（cn-#119）
        assertThat(sent.path("Receiver").path("Name").asString()).isEqualTo("张三");
        assertThat(sent.path("IsNotice").isInt()).isTrue();
        assertThat(sent.path("IsNotice").asInt()).isZero();
        assertThat(sent.path("StartDate").asString()).isEqualTo("2026-12-03 11:00:00");
        assertThat(sent.path("EndDate").asString()).isEqualTo("2026-12-03 18:00:00");
    }

    @Test
    void pickupSlotStaysWithinCourierHours() {
        assertThat(slot("2026-12-02T22:00:00Z")).containsExactly("2026-12-03 09:00:00", "2026-12-03 18:00:00");
        assertThat(slot("2026-12-03T07:59:00Z")).containsExactly("2026-12-03 16:59:00", "2026-12-03 18:00:00");
        assertThat(slot("2026-12-03T08:00:00Z")).containsExactly("2026-12-04 09:00:00", "2026-12-04 18:00:00");
    }

    private static java.util.List<String> slot(String now) {
        return java.util.Arrays.stream(KdniaoShippingProvider.pickupSlot(Instant.parse(now)))
                .map(KdniaoCodec.ACK_TIME::format)
                .toList();
    }

    @Test
    void returnsMayUseTheirOwnExpressType() {
        server.respondWith(r -> Response.json(KdniaoShippingProviderTckTest.ORDERED));
        CallContext ctx = ctx(Map.of("exp-type", "247", "return-exp-type", "2"));
        var labels = provider.labels().orElseThrow();
        var out = (ShipmentOutcome.Purchased) labels.createShipment(
                ctx, new CreateShipmentRequest("E#1", draft(ShipmentDirection.OUTBOUND), null, "PDF", "E"));
        assertThat(data(server.requests().getLast()).path("ExpType").asString()).isEqualTo("247");
        assertThat(out.label().serviceLevel()).isEqualTo("SF_247");
        var ret = (ShipmentOutcome.Purchased) labels.createShipment(
                ctx, new CreateShipmentRequest("E#2", draft(ShipmentDirection.RETURN), null, "PDF", "E"));
        assertThat(data(server.requests().getLast()).path("ExpType").asString()).isEqualTo("2");
        assertThat(ret.label().serviceLevel()).isEqualTo("SF_2");
        // 没配退货类型（部署环境留空）时与正向件相同
        labels.createShipment(
                ctx(Map.of("exp-type", "2", "return-exp-type", "")),
                new CreateShipmentRequest("E#3", draft(ShipmentDirection.RETURN), null, "PDF", "E"));
        assertThat(data(server.requests().getLast()).path("ExpType").asString()).isEqualTo("2");
    }

    private ShipmentOutcome createFailing(String reason) {
        server.clear();
        server.respondWith(
                r -> Response.json("{\"Success\":false,\"ResultCode\":\"105\",\"Reason\":\"" + reason + "\"}"));
        return provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of()),
                        new CreateShipmentRequest("F#1", draft(ShipmentDirection.OUTBOUND), null, "PDF", "F"));
    }

    /** 105 下的业务失败按 Reason 归类；认不出的仍按结果未知重试（cn-#93）。 */
    @Test
    void businessFailuresAreClassifiedByReason() {
        var balance = (ShipmentOutcome.Rejected) createFailing("没有可用套餐");
        assertThat(balance.reason()).isEqualTo(ShippingReasons.INSUFFICIENT_BALANCE);
        assertThat(balance.providerCode()).isEqualTo("105 没有可用套餐");
        assertThat(((ShipmentOutcome.Rejected) createFailing("月结账号余额不足")).reason())
                .isEqualTo(ShippingReasons.INSUFFICIENT_BALANCE);
        assertThat(((ShipmentOutcome.Rejected) createFailing("收件地址超出服务范围")).reason())
                .isEqualTo(ShippingReasons.ADDRESS_INVALID);
        SpiException account = catchThrowableOfType(SpiException.class, () -> createFailing("月结卡号与寄件地址不符"));
        assertThat(account.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(account.getMessage()).contains("月结卡号与寄件地址不符");
        SpiException unknown = catchThrowableOfType(SpiException.class, () -> createFailing("系统繁忙"));
        assertThat(unknown.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        assertThat(unknown.getMessage()).contains("105 系统繁忙");
    }

    @Test
    void failureReasonsCarryNoPersonalData() {
        var r = (ShipmentOutcome.Rejected)
                createFailing("收件人张三 139-0000-0000 浙江省杭州市西湖区文三路 90 号 地址无法识别，卡号7550000000" + "，请核对".repeat(40));
        assertThat(r.reason()).isEqualTo(ShippingReasons.ADDRESS_INVALID);
        assertThat(r.providerCode())
                .contains("浙江省杭州市西湖区")
                .contains("地址无法识别")
                .doesNotContain("张三", "0000", "文三路")
                .hasSizeLessThanOrEqualTo(KdniaoShippingProvider.REASON_MAX + 4);
    }

    @Test
    void duplicateOrderReturnsTheFirstWaybillAndOtherCarriersGetHtml() {
        server.respondWith(r -> Response.json(KdniaoShippingProviderTckTest.ORDERED
                .replace("\"SF\"", "\"ZTO\"")
                .replace("\"ResultCode\":\"100\"", "\"ResultCode\":\"106\"")
                .replace("\"Success\":true", "\"Success\":false")));
        ShipmentOutcome o = provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of("shipper-code", "ZTO")),
                        new CreateShipmentRequest("K#1", draft(ShipmentDirection.OUTBOUND), null, "PDF", "K"));
        var label = ((ShipmentOutcome.Purchased) o).label();
        assertThat(label.trackingNo()).isEqualTo("SF1000000000001");
        assertThat(label.carrierCode()).isEqualTo("ZTO");
        assertThat(label.labelFormat()).isEqualTo("HTML");
        assertThat(data(server.requests().getFirst()).has("LogisticsRouteCode")).isFalse();
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.labels().orElseThrow().downloadLabel(ctx(Map.of()), label.labelUrl()));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);

        // 106 却没带运单号：结果不明，平台以同一订单编号重试
        server.clear();
        server.respondWith(
                r -> Response.json("{\"EBusinessID\":\"1237100\",\"ResultCode\":\"106\",\"Reason\":\"该订单号已下单成功\"}"));
        assertThat(catchThrowableOfType(
                                SpiException.class,
                                () -> provider.labels()
                                        .orElseThrow()
                                        .createShipment(
                                                ctx(Map.of()),
                                                new CreateShipmentRequest(
                                                        "K#1", draft(ShipmentDirection.OUTBOUND), null, "PDF", "K")))
                        .kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    void rejectionsAndConfigErrors() {
        CreateShipmentRequest req =
                new CreateShipmentRequest("K#2", draft(ShipmentDirection.OUTBOUND), null, "PDF", "K");
        server.respondWith(r -> Response.json("{\"Success\":false,\"ResultCode\":\"204\"}"));
        assertThat(((ShipmentOutcome.Rejected) provider.labels().orElseThrow().createShipment(ctx(Map.of()), req))
                        .reason())
                .isEqualTo(ShippingReasons.INSUFFICIENT_BALANCE);
        server.clear();
        server.respondWith(r -> Response.json("{\"Success\":false,\"ResultCode\":\"203\"}"));
        assertThat(catchThrowableOfType(
                                SpiException.class,
                                () -> provider.labels().orElseThrow().createShipment(ctx(Map.of()), req))
                        .kind())
                .isEqualTo(SpiException.Kind.AUTH_FAILED);
    }

    @Test
    void sfLabelFileComesFrom1157() {
        String file = server.baseUrl() + "/files/label.pdf";
        server.respondWith(r -> {
            if (r.pathOnly().startsWith("/files/")) {
                return new Response(200, "application/pdf", "%PDF-1.4 tck", Duration.ZERO);
            }
            return Response.json(
                    "{\"Success\":true,\"ResultCode\":\"100\",\"Order\":{\"LogisticCode\":\"SF1\",\"TemplateData\":["
                            + "{\"LogisticCode\":\"SF1\",\"WaybillType\":\"1\",\"TemplateUrl\":\"" + file + "\"}]}}");
        });
        byte[] pdf = provider.labels().orElseThrow().downloadLabel(ctx(Map.of()), "kdniao:SF:O-1:SF1");
        assertThat(new String(pdf, StandardCharsets.UTF_8)).startsWith("%PDF");
        JsonNode d = data(server.requests().getFirst());
        assertThat(form(server.requests().getFirst())).containsEntry("RequestType", "1157");
        assertThat(d.path("OrderCode").asString()).isEqualTo("O-1");
        assertThat(d.path("Data").get(0).path("WaybillType").asInt()).isEqualTo(1);
    }

    @Test
    void voidCancelsOrIsRejected() {
        server.respondWith(r -> Response.json("{\"Success\":true,\"ResultCode\":\"100\"}"));
        assertThat(provider.labels()
                        .orElseThrow()
                        .voidShipment(ctx(Map.of()), "SF:O-1:SF1")
                        .status())
                .isEqualTo(VoidStatus.REFUNDED);
        JsonNode d = data(server.requests().getFirst());
        assertThat(d.path("ExpNo").asString()).isEqualTo("SF1");
        assertThat(form(server.requests().getFirst())).containsEntry("RequestType", "1147");
        server.clear();
        server.respondWith(r -> Response.json("{\"Success\":false,\"ResultCode\":\"105\",\"Reason\":\"已揽件\"}"));
        assertThat(provider.labels()
                        .orElseThrow()
                        .voidShipment(ctx(Map.of()), "ZTO:O-2:73")
                        .status())
                .isEqualTo(VoidStatus.REJECTED);
    }

    /** 取消与查询的限流、鉴权、临时故障与请求问题不当终态（变更 iteration-5 #851）。 */
    @Test
    void voidAndQueryFailuresThatAreNotBusinessResultsThrow() {
        Map<String, SpiException.Kind> kinds = Map.of(
                "405", SpiException.Kind.RATE_LIMITED,
                "104", SpiException.Kind.AUTH_FAILED,
                "211", SpiException.Kind.AUTH_FAILED,
                "224", SpiException.Kind.RETRYABLE,
                "", SpiException.Kind.RETRYABLE,
                "101", SpiException.Kind.INVALID_REQUEST);
        kinds.forEach((code, kind) -> {
            server.clear();
            server.respondWith(r -> Response.json("{\"Success\":false,\"ResultCode\":\"" + code + "\"}"));
            assertThat(catchThrowableOfType(
                                    SpiException.class,
                                    () -> provider.labels().orElseThrow().voidShipment(ctx(Map.of()), "ZTO:O-2:73"))
                            .kind())
                    .as("void %s", code)
                    .isEqualTo(kind);
            assertThat(catchThrowableOfType(
                                    SpiException.class,
                                    () -> provider.tracking().orElseThrow().query(ctx(Map.of()), "ZTO", "73"))
                            .kind())
                    .as("query %s", code)
                    .isEqualTo(kind);
        });
        // 其余业务结果：查无轨迹仍为空列表
        server.clear();
        server.respondWith(r -> Response.json("{\"Success\":false,\"ResultCode\":\"301\"}"));
        assertThat(provider.tracking().orElseThrow().query(ctx(Map.of()), "ZTO", "73"))
                .isEmpty();
    }

    @Test
    void pushCarriesSeveralWaybillsAndAnswersInKdniaosFormat() {
        ParsedWebhook p = provider.webhooks()
                .parseAll(ctx(Map.of()), KdniaoShippingProviderTckTest.push(KdniaoFixtures.PUSH, KEY));
        assertThat(p.notifications()).hasSize(2);
        var sf = p.notifications().get(0);
        assertThat(sf.kind()).isEqualTo(NotificationKind.TRACKING);
        assertThat(sf.providerShipmentId()).isEqualTo("SF:D20261203001-1:SF1000000000001");
        assertThat(sf.providerEventId()).startsWith("SF:SF1000000000001:").hasSizeLessThanOrEqualTo(64);
        assertThat(sf.events())
                .extracting(e -> e.status())
                .containsExactly(TrackStatus.PICKED_UP, TrackStatus.OUT_FOR_DELIVERY);
        assertThat(sf.events().getLast().eventTime()).isEqualTo(Instant.parse("2026-12-03T01:30:00Z"));
        assertThat(sf.events().getLast().location()).isEqualTo("杭州市");
        var zto = p.notifications().get(1);
        assertThat(zto.kind()).isEqualTo(NotificationKind.IGNORED);
        assertThat(zto.providerShipmentId()).isNull();
        assertThat(p.ackContentType()).isEqualTo("application/json");
        assertThat(p.ackBody())
                .isEqualTo(
                        "{\"EBusinessID\":\"1237100\",\"UpdateTime\":\"2026-12-03 10:00:00\",\"Success\":true,\"Reason\":\"\"}");
        // 同样的轨迹再推：去重键相同；多一个轨迹点：去重键不同
        ParsedWebhook again = provider.webhooks()
                .parseAll(ctx(Map.of()), KdniaoShippingProviderTckTest.push(KdniaoFixtures.PUSH, KEY));
        assertThat(again.notifications().get(0).providerEventId()).isEqualTo(sf.providerEventId());
        String more = KdniaoFixtures.PUSH.replace(
                "\"Action\":\"202\"}]",
                "\"Action\":\"202\"},{\"AcceptTime\":\"2026-12-03 11:00:00\",\"AcceptStation\":\"已签收\",\"Action\":\"301\"}]");
        var signed = provider.webhooks()
                .parseAll(ctx(Map.of()), KdniaoShippingProviderTckTest.push(more, KEY))
                .notifications()
                .get(0);
        assertThat(signed.providerEventId()).isNotEqualTo(sf.providerEventId());
        assertThat(signed.events().getLast().status()).isEqualTo(TrackStatus.DELIVERED);
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void pushFromAnotherAccountIsRejected() {
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.webhooks()
                        .parseAll(
                                ctx(Map.of("ebusiness-id", "999")),
                                KdniaoShippingProviderTckTest.push(KdniaoFixtures.PUSH, KEY)));
        assertThat(e.reasonCode()).contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID);
    }

    @Test
    void codecHelpers() {
        assertThat(KdniaoCodec.orderCode("D20261203001#1")).isEqualTo("D20261203001-1");
        String longKey = "DELIVERY-" + "9".repeat(40) + "#12";
        assertThat(KdniaoCodec.orderCode(longKey)).hasSize(30).isEqualTo(KdniaoCodec.orderCode(longKey));
        assertThat(KdniaoCodec.status("211")).isEqualTo(TrackStatus.OUT_FOR_DELIVERY);
        assertThat(KdniaoCodec.status("404")).isEqualTo(TrackStatus.RETURN_TO_SENDER);
        assertThat(KdniaoCodec.status("412")).isEqualTo(TrackStatus.EXCEPTION);
        assertThat(KdniaoCodec.status("10")).isEqualTo(TrackStatus.PRE_TRANSIT);
        assertThat(KdniaoCodec.time("2014/06/25 08:05:37")).isEqualTo(Instant.parse("2014-06-25T00:05:37Z"));
        assertThat(KdniaoCodec.clean("A&B#C<D>")).isEqualTo("A B C D");
        assertThat(KdniaoCodec.clean("1/2 号")).isEqualTo("1 2 号");
        // 技术文档 §2.2 的示例
        assertThat(KdniaoCodec.sign(
                        "{'OrderCode':'','ShipperCode':'SF','LogisticCode':'118954907573'}",
                        "56da2cf8-c8a2-44b2-b6fa-476cd7d1ba17"))
                .isEqualTo("OWFhM2I5N2ViM2U2MGRkMjc4YzU2NmVlZWI3ZDk0MmE=");
    }

    /** 免费测试接口（tracking-tier = free，沙箱与开通首月）；增值版缺省见 {@link #paidTrackingIsTheDefaultAndSfCarriesThePhoneTail()}。 */
    @Test
    void trackingQueryAndSubscribe() {
        server.respondWith(r -> "1002".equals(form(r).get("RequestType"))
                ? Response.json(
                        "{\"Success\":true,\"ShipperCode\":\"SF\",\"LogisticCode\":\"SF1\",\"State\":\"3\",\"Traces\":["
                                + "{\"AcceptTime\":\"2026-12-02 18:00:00\",\"AcceptStation\":\"已揽收\"},{\"AcceptTime\":\"2026-12-03 18:00:00\",\"AcceptStation\":\"已签收\"}]}")
                : Response.json("{\"Success\":true,\"UpdateTime\":\"2026-12-03 10:00:00\"}"));
        Map<String, String> free = Map.of("tracking-tier", "free");
        var events = provider.tracking().orElseThrow().query(ctx(free), "SF", "SF1");
        assertThat(events).extracting(e -> e.status()).containsExactly(TrackStatus.IN_TRANSIT, TrackStatus.DELIVERED);
        provider.tracking().orElseThrow().subscribe(ctx(free), "ZTO", "73");
        assertThat(data(server.requests().getLast()).path("ShipperCode").asString())
                .isEqualTo("ZTO");
        assertThat(form(server.requests().getLast())).containsEntry("RequestType", "1008");
    }

    @Test
    void paidTrackingIsTheDefaultAndSfCarriesThePhoneTail() {
        server.respondWith(r -> "8001".equals(form(r).get("RequestType"))
                ? Response.json(
                        "{\"Success\":true,\"ShipperCode\":\"SF\",\"LogisticCode\":\"SF1\",\"State\":\"2\",\"Traces\":["
                                + "{\"AcceptTime\":\"2026-12-02 18:00:00\",\"AcceptStation\":\"已揽收\"}]}")
                : Response.json("{\"Success\":true,\"UpdateTime\":\"2026-12-03 10:00:00\"}"));
        var tracking = provider.tracking().orElseThrow();
        TrackingHint hint = TrackingHint.ofPhone("13900008000");

        assertThat(tracking.query(ctx(Map.of()), "SF", "SF1", hint)).hasSize(1);
        TaxStubServer.Request q = server.requests().getLast();
        assertThat(form(q)).containsEntry("RequestType", "8001");
        assertThat(data(q).path("CustomerName").asString()).isEqualTo("8000");

        tracking.subscribe(ctx(Map.of()), "SF", "SF2", hint);
        TaxStubServer.Request sub = server.requests().getLast();
        assertThat(form(sub)).containsEntry("RequestType", "8008");
        assertThat(data(sub).path("CustomerName").asString()).isEqualTo("8000");

        // 中通同样必填；其他快递公司不可传；没有提示时顺丰也不传
        tracking.subscribe(ctx(Map.of()), "ZTO", "73", hint);
        assertThat(data(server.requests().getLast()).path("CustomerName").asString())
                .isEqualTo("8000");
        tracking.subscribe(ctx(Map.of()), "YTO", "YT1", hint);
        assertThat(data(server.requests().getLast()).has("CustomerName")).isFalse();
        tracking.query(ctx(Map.of("tracking-tier", "PAID")), "SF", "SF1");
        assertThat(form(server.requests().getLast())).containsEntry("RequestType", "8001");
        assertThat(data(server.requests().getLast()).has("CustomerName")).isFalse();
    }

    @Test
    void labelRemarkIsCutToTwentyCharacters() {
        server.respondWith(r -> Response.json(KdniaoShippingProviderTckTest.ORDERED));
        ShipmentDraft base = draft(ShipmentDirection.OUTBOUND);
        ShipmentOptions o = base.options();
        ShipmentDraft d = new ShipmentDraft(
                base.from(),
                base.to(),
                base.parcel(),
                base.direction(),
                base.candidateServices(),
                new ShipmentOptions(
                        o.signature(),
                        o.insuranceAmount(),
                        o.hazmatClass(),
                        o.poBox(),
                        "一二三四五六七八九十一二三四五六七八九十多余",
                        false,
                        "马克杯#1"));
        provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of()), new CreateShipmentRequest("D20261203002#1", d, null, "PDF", "D20261203002"));
        assertThat(data(server.requests().getFirst()).path("Remark").asString()).isEqualTo("一二三四五六七八九十一二三四五六七八九十");
        assertThat(data(server.requests().getFirst())
                        .path("Commodity")
                        .path(0)
                        .path("GoodsName")
                        .asString())
                .isEqualTo("马克杯 1");
    }
}
