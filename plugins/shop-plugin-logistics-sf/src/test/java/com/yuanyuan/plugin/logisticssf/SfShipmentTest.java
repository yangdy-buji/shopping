package com.yuanyuan.plugin.logisticssf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.NotificationKind;
import com.yuanyuan.spi.logistics.Parcel;
import com.yuanyuan.spi.logistics.ParsedWebhook;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOptions;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.TrackStatus;
import com.yuanyuan.spi.logistics.TrackingEvent;
import com.yuanyuan.spi.logistics.TrackingHint;
import com.yuanyuan.spi.logistics.VoidStatus;
import com.yuanyuan.spi.logistics.WebhookRequest;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 顺丰打单、取消、面单、轨迹与推送（cn-#126）：进程内录制服务器，不访问顺丰；收寄件信息全部虚构。 */
class SfShipmentTest {

    static final String KEY = "push-key-0123456789abcdef";
    static final ShippingParty WAREHOUSE = party("仓库发货组", "观澜大道 1 号", "深圳市", "广东省", "龙华区", "0755-88880000");
    static final ShippingParty BUYER = party("张三", "文三路 90 号", "杭州市", "浙江省", "西湖区", "13900000000");

    TaxStubServer server;
    // 北京时间 10:00
    final SfShippingProvider provider = new SfShippingProvider(Clock.fixed(SfFlowTest.NOW, ZoneOffset.UTC));

    @BeforeEach
    void start() {
        server = new TaxStubServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    static ShippingParty party(
            String name, String street, String city, String province, String district, String phone) {
        return new ShippingParty(
                name, null, new Address(street, null, city, province, "", "CN", district, "000000"), phone, null, true);
    }

    CallContext ctx(Map<String, String> extra) {
        Map<String, String> s = new HashMap<>(Map.of("base-url", server.baseUrl() + "/std/service"));
        s.putAll(extra);
        return TaxEngineProviderTck.callContext(
                Map.of("partnerId", "PARTNER1", "checkWord", "cw", "monthlyCard", "CARD0", "pushToken", KEY), s);
    }

    static CreateShipmentRequest request(ShippingParty to, ShipmentDirection direction, boolean pickup) {
        return new CreateShipmentRequest(
                "DL202612240001#1",
                new ShipmentDraft(
                        WAREHOUSE,
                        to,
                        new Parcel(new BigDecimal("35.27"), null, null, null, null),
                        direction,
                        List.of(),
                        new ShipmentOptions(false, null, null, false, "易碎", pickup, "陶瓷马克杯")),
                null,
                "PDF",
                "DL202612240001");
    }

    ShipmentOutcome buy(ShippingParty to) {
        return provider.labels()
                .orElseThrow()
                .createShipment(ctx(Map.of()), request(to, ShipmentDirection.OUTBOUND, false));
    }

    JsonNode sent(int i) {
        return SfClient.JSON.readTree(SfFlowTest.form(server.requests().get(i)).get("msgData"));
    }

    @Test
    void orderCarriesContactsWeightAndMonthlyCard() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.order(2, null)));
        PurchasedLabel label = ((ShipmentOutcome.Purchased) buy(BUYER)).label();
        assertThat(label.trackingNo()).isEqualTo(SfFixtures.WAYBILL);
        assertThat(label.carrierCode()).isEqualTo("SF");
        assertThat(label.serviceLevel()).isEqualTo("SF_2");
        assertThat(label.postage().amount()).isZero();
        // 平台列宽 64；面单地址不是网址，平台打单后取回保存
        assertThat(label.providerShipmentId()).hasSizeLessThanOrEqualTo(64);
        assertThat(label.labelUrl()).isEqualTo("sf:" + label.providerShipmentId());

        JsonNode m = sent(0);
        assertThat(m.path("orderId").asString()).startsWith("DL202612240001-1-");
        assertThat(m.path("monthlyCard").asString()).isEqualTo("CARD0");
        assertThat(m.path("payMethod").asInt()).isEqualTo(1);
        assertThat(m.path("expressTypeId").asInt()).isEqualTo(2);
        assertThat(m.path("totalWeight").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(m.path("isDocall").asInt()).isZero();
        assertThat(m.has("sendStartTm")).isFalse();
        assertThat(m.path("remark").asString()).isEqualTo("易碎");
        assertThat(m.path("cargoDetails").path(0).path("name").asString()).isEqualTo("陶瓷马克杯");
        JsonNode from = m.path("contactInfoList").path(0);
        JsonNode to = m.path("contactInfoList").path(1);
        assertThat(from.path("contactType").asInt()).isEqualTo(1);
        assertThat(from.path("tel").asString()).isEqualTo("0755-88880000");
        assertThat(to.path("contactType").asInt()).isEqualTo(2);
        assertThat(to.path("mobile").asString()).isEqualTo("13900000000");
        assertThat(to.path("county").asString()).isEqualTo("西湖区");
    }

    @Test
    void returnsSwapTheContactsAndBookAPickup() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.order(2, null)));
        provider.labels()
                .orElseThrow()
                .createShipment(
                        ctx(Map.of("return-express-type", "231")), request(BUYER, ShipmentDirection.RETURN, false));
        JsonNode m = sent(0);
        assertThat(m.path("contactInfoList").path(0).path("contact").asString()).isEqualTo("张三");
        assertThat(m.path("contactInfoList").path(1).path("contact").asString()).isEqualTo("仓库发货组");
        assertThat(m.path("expressTypeId").asInt()).isEqualTo(231);
        assertThat(m.path("isDocall").asInt()).isEqualTo(1);
        assertThat(m.path("sendStartTm").asString()).isEqualTo("2026-12-24 11:00:00");
        assertThat(m.path("extraInfoList").path(0).path("attrVal").asString()).isEqualTo("2026-12-24 18:00:00");
    }

    @Test
    void aDuplicateOrderIsLookedUpAndNeverBoughtTwice() {
        server.respondWith(r -> SfFixtures.ok(
                r.body().contains(SfLabels.SEARCH) ? SfFixtures.order(2, null) : SfFixtures.error("8016")));
        assertThat(((ShipmentOutcome.Purchased) buy(BUYER)).label().trackingNo())
                .isEqualTo(SfFixtures.WAYBILL);
        assertThat(sent(1).path("orderId").asString())
                .isEqualTo(sent(0).path("orderId").asString());

        // 说重复又查不到，不能当成没下单
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error(r.body().contains(SfLabels.SEARCH) ? "8018" : "8016")));
        assertThat(catchThrowableOfType(SpiException.class, () -> buy(BUYER)).kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);

        // 沙箱实测：订单号取消过，下单报 8016、查单报 8037；没有有效运单，重试也不会成功
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error(r.body().contains(SfLabels.SEARCH) ? "8037" : "8016")));
        ShipmentOutcome.Rejected cancelled = (ShipmentOutcome.Rejected) buy(BUYER);
        assertThat(cancelled.reason()).isEqualTo(ShippingReasons.CARRIER_REJECTED);
        assertThat(cancelled.toString()).contains("8037").doesNotContain("tck");
    }

    @Test
    void retriesReuseTheOrderIdUntilTheAddressChanges() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.order(3, "1")));
        ShipmentOutcome.Rejected rejected = (ShipmentOutcome.Rejected) buy(BUYER);
        assertThat(rejected.reason()).isEqualTo(ShippingReasons.ADDRESS_INVALID);
        buy(BUYER);
        buy(party("张三", "文三路 91 号", "杭州市", "浙江省", "西湖区", "13900000000"));
        assertThat(sent(1).path("orderId")).isEqualTo(sent(0).path("orderId"));
        assertThat(sent(2).path("orderId")).isNotEqualTo(sent(0).path("orderId"));
        // 作废后重打序号会变：再长的发货单号，订单号也不同，不会取回已取消的那张
        String longNo = "X".repeat(64);
        assertThat(SfCodec.orderId(longNo + "#1", "c")).hasSizeLessThanOrEqualTo(43);
        assertThat(SfCodec.orderId(longNo + "#1", "c")).isNotEqualTo(SfCodec.orderId(longNo + "#2", "c"));
    }

    @Test
    void orderErrorsAreSortedIntoRejectedAccountAndUnknown() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error("8196")));
        assertThat(((ShipmentOutcome.Rejected) buy(BUYER)).reason()).isEqualTo(ShippingReasons.ADDRESS_INVALID);
        // 沙箱实测：缺电话或详细地址报 20004，没有下单
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error("20004")));
        assertThat(((ShipmentOutcome.Rejected) buy(BUYER)).reason()).isEqualTo(ShippingReasons.ADDRESS_INVALID);
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error("8119")));
        SpiException account = catchThrowableOfType(SpiException.class, () -> buy(BUYER));
        assertThat(account.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(account.getMessage()).contains("8119 月结卡号").doesNotContain("CARD0", "tck");
        for (String unclear : List.of("9999", "S0003")) {
            server.respondWith(r -> SfFixtures.ok(SfFixtures.error(unclear)));
            assertThat(catchThrowableOfType(SpiException.class, () -> buy(BUYER))
                            .kind())
                    .as(unclear)
                    .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        }
        // 人工确认中、还没有运单号
        server.respondWith(r -> SfFixtures.ok(SfFixtures.order(1, null).replace(SfFixtures.WAYBILL, "")));
        assertThat(catchThrowableOfType(SpiException.class, () -> buy(BUYER)).kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    void labelIsPrintedOnDemandAndTheTokenGoesOnlyToSf() {
        String ref = "sf:DL1-1-abc:" + SfFixtures.WAYBILL;
        String[] url = {server.baseUrl() + "/file.pdf"};
        server.respondWith(r -> r.body().contains(SfLabels.PRINT)
                ? SfFixtures.ok(
                        "{\"success\":true,\"obj\":{\"files\":[{\"url\":\"" + url[0] + "\",\"token\":\"T1\"}]}}")
                : Response.json("%PDF-1.4"));
        assertThat(new String(provider.labels().orElseThrow().downloadLabel(ctx(Map.of()), ref)))
                .startsWith("%PDF");
        JsonNode m = sent(0);
        assertThat(m.path("templateCode").asString()).isEqualTo("fm_150_standard_PARTNER1");
        assertThat(m.path("documents").path(0).path("masterWaybillNo").asString())
                .isEqualTo(SfFixtures.WAYBILL);
        assertThat(m.path("sync").asBoolean()).isTrue();

        for (String other : List.of(
                "https://sf-express.com.evil.test/a.pdf",
                "http://eos.sf-express.com/a.pdf",
                "file:///etc/passwd",
                "")) {
            server.clear();
            url[0] = other;
            SpiException e = catchThrowableOfType(
                    SpiException.class, () -> provider.labels().orElseThrow().downloadLabel(ctx(Map.of()), ref));
            assertThat(e).as(other).isNotNull();
            assertThat(server.requests()).as(other).hasSize(1);
        }
    }

    @Test
    void cancelIsDoneOrRejected() {
        String ref = "DL1-1-abc:" + SfFixtures.WAYBILL;
        Map<String, VoidStatus> cases = Map.of(
                SfFixtures.CANCELLED,
                VoidStatus.REFUNDED,
                SfFixtures.CANCELLED.replace("\"resStatus\":2", "\"resStatus\":1"),
                VoidStatus.REJECTED,
                SfFixtures.error("8037"),
                VoidStatus.REFUNDED,
                SfFixtures.error("8019"),
                VoidStatus.REJECTED);
        cases.forEach((body, status) -> {
            server.respondWith(r -> SfFixtures.ok(body));
            assertThat(provider.labels()
                            .orElseThrow()
                            .voidShipment(ctx(Map.of()), ref)
                            .status())
                    .as(body)
                    .isEqualTo(status);
        });
        assertThat(sent(0).path("dealType").asInt()).isEqualTo(2);
        assertThat(sent(0).path("orderId").asString()).isEqualTo("DL1-1-abc");
    }

    @Test
    void routesAreSortedAndMapped() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.ROUTES));
        List<TrackingEvent> events = provider.tracking()
                .orElseThrow()
                .query(ctx(Map.of()), "SF", SfFixtures.WAYBILL, new TrackingHint("0000"));
        assertThat(events)
                .extracting(TrackingEvent::status)
                .containsExactly(TrackStatus.PICKED_UP, TrackStatus.OUT_FOR_DELIVERY, TrackStatus.DELIVERED);
        assertThat(sent(0).path("checkPhoneNo").asString()).isEqualTo("0000");
        assertThat(sent(0).path("trackingType").asString()).isEqualTo("1");
        assertThat(provider.tracking().orElseThrow().query(ctx(Map.of()), "ZTO", "Z1"))
                .isEmpty();
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    void pushIsOnlyATriggerForTheQuery() {
        server.respondWith(r -> SfFixtures.ok(SfFixtures.ROUTES));
        ParsedWebhook w = push(KEY, SfFixtures.push(SfFixtures.WAYBILL, "DL1-1-abc"));
        assertThat(w.ackBody()).contains("\"return_code\":\"0000\"");
        assertThat(w.notifications()).singleElement().satisfies(n -> {
            assertThat(n.kind()).isEqualTo(NotificationKind.TRACKING);
            assertThat(n.providerShipmentId()).isEqualTo("DL1-1-abc:" + SfFixtures.WAYBILL);
            assertThat(n.events()).extracting(TrackingEvent::description).doesNotContain("推送里的内容不采用");
        });
        assertThat(sent(0).path("trackingType").asString()).isEqualTo("2");
        assertThat(sent(0).path("trackingNumber").path(0).asString()).isEqualTo("DL1-1-abc");
        // 回查结果里没有这个运单：收下、不更新
        assertThat(push(KEY, SfFixtures.push("SF999", "DL1-1-abc")).notifications())
                .singleElement()
                .satisfies(n -> assertThat(n.kind()).isEqualTo(NotificationKind.IGNORED));
    }

    @Test
    void pushWithoutTheAddressKeyIsRejectedAndAFailedQueryIsNot() {
        byte[] body = SfFixtures.push(SfFixtures.WAYBILL, "DL1-1-abc");
        assertThat(catchThrowableOfType(SpiException.class, () -> push("", body))
                        .reasonCode())
                .contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID);
        assertThat(server.requests()).isEmpty();
        server.respondWith(r -> SfFixtures.ok(SfFixtures.error("S0002")));
        assertThat(catchThrowableOfType(SpiException.class, () -> push(KEY, body))
                        .kind())
                .isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    void withoutAPushKeyOnlyPushesAreRefused() {
        CallContext noKey = TaxEngineProviderTck.callContext(
                Map.of("partnerId", "PARTNER1", "checkWord", "cw", "monthlyCard", "CARD0"),
                Map.of("base-url", server.baseUrl() + "/std/service"));
        assertThat(catchThrowableOfType(
                                SpiException.class,
                                () -> provider.webhooks()
                                        .parseAll(
                                                noKey,
                                                new WebhookRequest(
                                                        Map.of(WebhookRequest.PATH_TOKEN, ""),
                                                        SfFixtures.push(SfFixtures.WAYBILL, "DL1-1-abc"))))
                        .reasonCode())
                .contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID);
        server.respondWith(r -> SfFixtures.ok(SfFixtures.order(2, null)));
        assertThat(provider.labels()
                        .orElseThrow()
                        .createShipment(noKey, request(BUYER, ShipmentDirection.OUTBOUND, false)))
                .isInstanceOf(ShipmentOutcome.Purchased.class);
    }

    ParsedWebhook push(String key, byte[] body) {
        return provider.webhooks()
                .parseAll(ctx(Map.of()), new WebhookRequest(Map.of(WebhookRequest.PATH_TOKEN, key), body));
    }
}
