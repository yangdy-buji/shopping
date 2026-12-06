package com.yuanyuan.plugin.logisticseasypost;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.NotificationKind;
import com.yuanyuan.spi.logistics.ShippingNotification;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.TrackStatus;
import com.yuanyuan.spi.logistics.VoidStatus;
import com.yuanyuan.spi.logistics.WebhookRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * EasyPost JSON 映射与 webhook 验签（样本字段取自 deploy/docker/easypost-mock/server.mjs 的 Event / Tracker / Shipment）。
 * 平台 SPI 计划 M3：随类从 channel-logistics 搬来，样本与断言不变；标准模型换成契约类型，验签失败由 {@code BizException(CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID)}
 * 换成契约分类 {@code INVALID_REQUEST(WEBHOOK_SIGNATURE_INVALID)}（平台适配器翻译回原错误码）。
 */
class EasyPostCodecTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Function<String, String> CARRIER = c -> c == null ? null : c.toUpperCase();

    static final String TRACKER_EVENT = """
            {"id":"evt_1","object":"Event","mode":"test","description":"tracker.updated",
             "previous_attributes":{"status":"in_transit"},
             "result":{"id":"trk_1","object":"Tracker","mode":"test","tracking_code":"9400100000000000000001",
               "status":"delivered","signed_by":"MOCK RECIPIENT","shipment_id":"shp_1","carrier":"USPS",
               "tracking_details":[
                 {"status":"delivered","status_detail":"arrived_at_destination","message":"Delivered, In/At Mailbox",
                  "datetime":"2026-12-10T10:00:02Z","tracking_location":{"city":"SAN FRANCISCO","state":"CA","zip":"94107"}},
                 {"status":"pre_transit","status_detail":"status_update","message":"Pre-Shipment information received",
                  "datetime":"2026-12-10T10:00:00Z","tracking_location":{"city":"SAN FRANCISCO","state":"CA","zip":"94107"}},
                 {"status":"unknown","message":"Status Not Available","datetime":"2026-12-10T10:00:01Z"},
                 {"status":"failure","status_detail":"delivery_exception","datetime":"2026-12-10T10:00:01Z","tracking_location":{}}
               ]}}
            """;

    @Test
    void trackerEventIsStandardizedSortedAndSkipsUnknown() {
        ShippingNotification n = EasyPostCodec.notification(JSON.readTree(TRACKER_EVENT), CARRIER);
        assertThat(n.kind()).isEqualTo(NotificationKind.TRACKING);
        assertThat(n.testMode()).isTrue();
        assertThat(n.providerShipmentId()).isEqualTo("shp_1");
        assertThat(n.events())
                .extracting(e -> e.status())
                .containsExactly(TrackStatus.PRE_TRANSIT, TrackStatus.EXCEPTION, TrackStatus.DELIVERED);
        var delivered = n.events().get(2);
        assertThat(delivered.signatureObtained()).isTrue();
        assertThat(delivered.zip()).isEqualTo("94107");
        assertThat(delivered.location()).isEqualTo("SAN FRANCISCO, CA");
        assertThat(delivered.rawCode()).isEqualTo("delivered/arrived_at_destination");
        assertThat(n.events().get(1).location()).isNull();
        assertThat(n.events().get(0).signatureObtained()).isFalse();
    }

    @Test
    void statusMappingCoversDesignTable() {
        assertThat(EasyPostCodec.trackStatus("available_for_pickup")).isEqualTo(TrackStatus.OUT_FOR_DELIVERY);
        assertThat(EasyPostCodec.trackStatus("return_to_sender")).isEqualTo(TrackStatus.RETURN_TO_SENDER);
        assertThat(EasyPostCodec.trackStatus("cancelled")).isEqualTo(TrackStatus.EXCEPTION);
        assertThat(EasyPostCodec.trackStatus("error")).isEqualTo(TrackStatus.EXCEPTION);
        assertThat(EasyPostCodec.trackStatus("in_transit")).isEqualTo(TrackStatus.IN_TRANSIT);
        assertThat(EasyPostCodec.trackStatus("unknown")).isNull();
        assertThat(EasyPostCodec.trackStatus(null)).isNull();
    }

    @Test
    void refundAndInvoiceAndIgnoredEvents() {
        ShippingNotification refund = EasyPostCodec.notification(
                JSON.readTree("{\"id\":\"evt_2\",\"mode\":\"production\",\"description\":\"refund.successful\","
                        + "\"result\":{\"object\":\"Refund\",\"status\":\"refunded\",\"shipment_id\":\"shp_9\"}}"),
                CARRIER);
        assertThat(refund.kind()).isEqualTo(NotificationKind.VOID_RESULT);
        assertThat(refund.voidStatus()).isEqualTo(VoidStatus.REFUNDED);
        assertThat(refund.testMode()).isFalse();
        ShippingNotification invoice = EasyPostCodec.notification(
                JSON.readTree("{\"id\":\"evt_3\",\"description\":\"shipment.invoice.updated\","
                        + "\"result\":{\"shipment_id\":\"shp_9\",\"amount\":\"1.255\"}}"),
                CARRIER);
        assertThat(invoice.kind()).isEqualTo(NotificationKind.COST_ADJUSTMENT);
        assertThat(invoice.costAdjustment().toPlainString()).isEqualTo("1.26");
        ShippingNotification other = EasyPostCodec.notification(
                JSON.readTree("{\"id\":\"evt_4\",\"description\":\"batch.created\",\"result\":{}}"), CARRIER);
        assertThat(other.kind()).isEqualTo(NotificationKind.IGNORED);
        assertThat(EasyPostCodec.voidStatus("rejected")).isEqualTo(VoidStatus.REJECTED);
        assertThat(EasyPostCodec.voidStatus("submitted")).isEqualTo(VoidStatus.SUBMITTED);
        assertThat(EasyPostCodec.voidStatus(null)).isEqualTo(VoidStatus.NONE);
    }

    @Test
    void ratesFilterCandidatesAndSortByPrice() {
        JsonNode shipment = JSON.readTree("""
                {"id":"shp_1","rates":[
                  {"id":"rate_a","carrier":"UPS","service":"Ground","rate":"11.35","delivery_days":4},
                  {"id":"rate_b","carrier":"USPS","service":"GroundAdvantage","rate":"5.10","delivery_days":3},
                  {"id":"rate_c","carrier":"USPS","service":"Priority","rate":"9.60","delivery_days":null}]}
                """);
        var all = EasyPostCodec.rates(shipment, List.of(), CARRIER);
        assertThat(all)
                .extracting(r -> r.serviceLevel())
                .containsExactly("USPS_GROUND_ADVANTAGE", "USPS_PRIORITY", "UPS_GROUND");
        assertThat(all.getFirst().rateId()).isEqualTo("shp_1|rate_b");
        assertThat(all.get(1).estDays()).isNull();
        var ups = EasyPostCodec.rates(shipment, List.of("UPS_GROUND"), CARRIER);
        assertThat(ups).singleElement().satisfies(r -> {
            assertThat(r.carrierCode()).isEqualTo("UPS");
            assertThat(r.rate().toPlainString()).isEqualTo("11.35");
        });
        assertThat(EasyPostCodec.standardService("DHL", "Express Worldwide")).isEqualTo("DHL_EXPRESS WORLDWIDE");
    }

    @Test
    void purchasedShipmentParsesLabelAndQrForm() {
        JsonNode s = JSON.readTree("""
                {"id":"shp_1","tracking_code":"1ZMOCK0000000001",
                 "selected_rate":{"carrier":"UPS","service":"Ground","rate":"11.35"},
                 "postage_label":{"label_url":"http://x/labels/pl_1.pdf","label_file_type":"application/pdf"},
                 "forms":[{"form_type":"label_qr_code","form_url":"http://x/qr.png"}]}
                """);
        var r = EasyPostCodec.purchased(s, CARRIER);
        assertThat(r.trackingNo()).isEqualTo("1ZMOCK0000000001");
        assertThat(r.serviceLevel()).isEqualTo("UPS_GROUND");
        assertThat(r.labelFormat()).isEqualTo("PDF");
        assertThat(r.qrCodeUrl()).isEqualTo("http://x/qr.png");
        assertThat(EasyPostCodec.purchased(JSON.readTree("{\"id\":\"shp_2\",\"postage_label\":null}"), CARRIER))
                .isNull();
        assertThat(EasyPostCodec.instant("not-a-date")).isNull();
    }

    @Test
    void labelCostAddsInsuranceFeeButNotOtherFees() {
        // 2026-12-06 真实测试接口的购买响应形态：保价 150 时 InsuranceFee 1.50 另列，不在 selected_rate 里（platform-spi #937）
        JsonNode insured = JSON.readTree("""
                {"id":"shp_3","tracking_code":"9400100000000000000001",
                 "selected_rate":{"carrier":"USPS","service":"GroundAdvantage","rate":"6.47"},
                 "postage_label":{"label_url":"http://x/labels/pl_3.pdf","label_file_type":"application/pdf"},
                 "insurance":"150.00",
                 "fees":[{"type":"LabelFee","amount":"0.00000"},{"type":"PostageFee","amount":"6.47000"},
                         {"type":"InsuranceFee","amount":"1.50000"}]}
                """);
        assertThat(EasyPostCodec.purchased(insured, CARRIER).postage().amount().toPlainString())
                .isEqualTo("7.97");
        JsonNode noFees = JSON.readTree("""
                {"id":"shp_4","tracking_code":"9400100000000000000002",
                 "selected_rate":{"carrier":"USPS","service":"GroundAdvantage","rate":"6.47"},
                 "postage_label":{"label_url":"http://x/labels/pl_4.pdf"}}
                """);
        assertThat(EasyPostCodec.purchased(noFees, CARRIER).postage().amount().toPlainString())
                .isEqualTo("6.47");
    }

    @Test
    void hazmatUsesUspsCodesAndReturnsDeclareUsedLithium() {
        // USPS 2023-07 起只收 CLASS_9_* 等新取值；旧的 SECONDARY_* 不出报价（platform-spi #936）
        assertThat(EasyPostCodec.hazmat("LIMITED_QUANTITY", false)).isEqualTo("LIMITED_QUANTITY");
        assertThat(EasyPostCodec.hazmat("LITHIUM_ION_CONTAINED", false)).isEqualTo("CLASS_9_NEW_LITHIUM_DEVICE");
        assertThat(EasyPostCodec.hazmat("LITHIUM_ION_PACKED_WITH", false)).isEqualTo("CLASS_9_NEW_LITHIUM_DEVICE");
        assertThat(EasyPostCodec.hazmat("LITHIUM_ION_STANDALONE", false)).isEqualTo("CLASS_9_NEW_LITHIUM_INDIVIDUAL");
        assertThat(EasyPostCodec.hazmat("LITHIUM_METAL_CONTAINED", false)).isEqualTo("CLASS_9_NEW_LITHIUM_DEVICE");
        assertThat(EasyPostCodec.hazmat("LITHIUM_ION_CONTAINED", true)).isEqualTo("CLASS_9_USED_LITHIUM");
        assertThat(EasyPostCodec.hazmat("LIMITED_QUANTITY", true)).isEqualTo("LIMITED_QUANTITY");
        assertThat(EasyPostCodec.hazmat("SOMETHING_NEW", false)).isEqualTo("LIMITED_QUANTITY");
        assertThat(EasyPostCodec.HAZMAT.values()).noneMatch(v -> v.startsWith("PRIMARY") || v.startsWith("SECONDARY"));
    }

    @Test
    void signatureMatchesOfficialSdkAndRejectsTampering() {
        byte[] body = TRACKER_EVENT.getBytes(StandardCharsets.UTF_8);
        String sig = EasyPostSignature.sign("ｓｅｃｒｅｔ", body); // 全角：NFKD 规范化后等同 "secret"
        assertThat(sig).isEqualTo(EasyPostSignature.sign("secret", body)).startsWith("hmac-sha256-hex=");
        assertThat(EasyPostSignature.verify("secret", sig, body)).isTrue();
        assertThat(EasyPostSignature.verify(
                        "secret", sig.toUpperCase().replace("HMAC-SHA256-HEX=", "hmac-sha256-hex="), body))
                .isTrue();
        assertThat(EasyPostSignature.verify("secret", sig, "x".getBytes(StandardCharsets.UTF_8)))
                .isFalse();
        assertThat(EasyPostSignature.verify("", sig, body)).isFalse();
        assertThat(EasyPostSignature.verify("secret", null, body)).isFalse();

        EasyPostShippingProvider p = new EasyPostShippingProvider();
        var ctx = EasyPostFixtures.ctx(
                Map.of("apiKey", "k", "webhookSecret", "secret"), Map.of("base-url", "http://127.0.0.1:1"));
        ShippingNotification n = p.webhooks().parse(ctx, new WebhookRequest(Map.of("x-hmac-signature", sig), body));
        assertThat(n.events()).hasSize(3);
        assertThatThrownBy(() -> p.webhooks().parse(ctx, new WebhookRequest(Map.of(), body)))
                .isInstanceOfSatisfying(
                        SpiException.class,
                        e -> assertThat(e.reasonCode()).contains(ShippingReasons.WEBHOOK_SIGNATURE_INVALID));
        byte[] garbage = "not json".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> p.webhooks()
                        .parse(
                                ctx,
                                new WebhookRequest(
                                        Map.of("x-hmac-signature", EasyPostSignature.sign("secret", garbage)),
                                        garbage)))
                .isInstanceOf(SpiException.class);
    }
}
