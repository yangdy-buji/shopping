package com.yuanyuan.plugin.logisticseasypost;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.logistics.AddressCheck;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.Parcel;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOptions;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 线格式对比（平台 SPI 计划 M3 步骤 6）：总控决定 M1–M4 不保留旧实现，所以迁移前平台客户端的请求录制一次存成 {@code easypost/wire-golden.txt}，
 * 包对同样的输入发出的请求须逐项相同：方法与路径、Authorization（Basic，密钥 + 冒号）、Accept、Content-Type、请求体（JSON 规范化后比较：
 * 迁移前用 {@code Map.of} / {@code HashMap}，键顺序本来就不固定）。覆盖比价、带保价购买、未带报价的一步购买（退货）、查已购、面单下载（改写 host、
 * 不带认证）、作废、轨迹订阅（承运商码映射到 EasyPost 的 FedEx）、查询、承运商为 OTHER 的查询、交接单与地址校验。
 */
class EasyPostWireParityTest {

    static final JsonMapper SORTED = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    static final String SHIPMENT = "{\"id\":\"shp_W1\",\"rates\":[{\"id\":\"rate_W1\",\"carrier\":\"USPS\","
            + "\"service\":\"GroundAdvantage\",\"rate\":\"5.10\",\"delivery_days\":3}]}";
    static final String BOUGHT = "{\"id\":\"shp_W1\",\"tracking_code\":\"9400W1\",\"postage_label\":{\"label_url\":"
            + "\"http://labels.example/files/postage_label/W1.pdf\",\"label_file_type\":\"application/pdf\"},"
            + "\"selected_rate\":{\"carrier\":\"USPS\",\"service\":\"GroundAdvantage\",\"rate\":\"5.10\"}}";

    @Test
    void requestsAreTheSameAsTheOldPlatformClient() {
        try (TaxStubServer server = new TaxStubServer()) {
            server.respondWith(r -> {
                String p = r.pathOnly();
                if (p.equals("/v2/shipments")) {
                    return Response.json(SHIPMENT);
                }
                if (p.endsWith("/buy") || p.equals("/v2/shipments/shp_W1")) {
                    return Response.json(BOUGHT);
                }
                if (p.endsWith("/refund")) {
                    return Response.json("{\"id\":\"shp_W1\",\"refund_status\":\"submitted\"}");
                }
                if (p.equals("/v2/trackers")) {
                    return Response.json(
                            "{\"id\":\"trk_W1\",\"tracking_code\":\"9400W1\",\"carrier\":\"FedEx\",\"tracking_details\":[]}");
                }
                if (p.equals("/v2/scan_forms")) {
                    return Response.json("{\"id\":\"sf_W1\",\"form_url\":\"http://labels.example/sf_W1.pdf\"}");
                }
                if (p.equals("/v2/addresses")) {
                    return Response.json("{\"street1\":\"1 MAIN ST\",\"city\":\"AUSTIN\",\"state\":\"TX\","
                            + "\"zip\":\"78701\",\"country\":\"US\",\"verifications\":{\"delivery\":{\"success\":true,"
                            + "\"errors\":[]}}}");
                }
                if (p.startsWith("/files/")) {
                    return new Response(200, "application/pdf", "%PDF-W1", java.time.Duration.ZERO);
                }
                return Response.json(404, "{\"error\":{\"code\":\"NOT_FOUND\"}}");
            });
            EasyPostShippingProvider p = new EasyPostShippingProvider();
            CallContext ctx = EasyPostFixtures.ctx(server.baseUrl(), Map.of("label-fetch-base-url", server.baseUrl()));
            ShippingParty from = new ShippingParty(
                    "Shipping Dept",
                    "Yuanyuan",
                    new Address("7901 Oakport St", null, "Oakland", "CA", "94621", "US"),
                    "5105550100",
                    null,
                    false);
            ShippingParty to = new ShippingParty(
                    "Jane Doe",
                    null,
                    new Address("1 Main St", "Apt 2", "Austin", "TX", "78701", "US"),
                    "5125550100",
                    "jane@example.test",
                    true);
            ShipmentDraft full = new ShipmentDraft(
                    from,
                    to,
                    new Parcel(
                            new BigDecimal("12.5"),
                            new BigDecimal("10"),
                            new BigDecimal("8"),
                            new BigDecimal("4"),
                            null),
                    ShipmentDirection.OUTBOUND,
                    List.of("USPS_GROUND_ADVANTAGE"),
                    new ShipmentOptions(
                            true,
                            Money.usd("150.00"),
                            "LITHIUM_ION_CONTAINED",
                            false,
                            "Leave at the side door please, thank you very much"));
            ShipmentDraft plain = new ShipmentDraft(
                    to,
                    from,
                    new Parcel(new BigDecimal("8"), null, null, null, null),
                    ShipmentDirection.RETURN,
                    List.of(),
                    null);
            var rates = p.rates().orElseThrow();
            var labels = p.labels().orElseThrow();
            var tracking = p.tracking().orElseThrow();
            rates.quote(ctx, full);
            labels.createShipment(ctx, new CreateShipmentRequest("K1", full, "shp_W1|rate_W1", "PDF", "PKG-W1"));
            labels.createShipment(ctx, new CreateShipmentRequest("K2", plain, null, "PDF", "RMA-W2"));
            labels.findPurchased(ctx, "shp_W1");
            labels.downloadLabel(ctx, "http://labels.example/files/postage_label/W1.pdf");
            labels.voidShipment(ctx, "shp_W1");
            tracking.subscribe(ctx, "FEDEX", "9400W1");
            tracking.query(ctx, "USPS", "9400W1");
            tracking.query(ctx, "OTHER", "9400W2");
            p.handover().orElseThrow().createHandover(ctx, List.of("shp_W1", "shp_W3"));
            p.addresses()
                    .orElseThrow()
                    .verify(
                            ctx,
                            new AddressCheck(
                                    "Jane Doe",
                                    "5125550100",
                                    new Address("1 Main St", "Apt 2", "Austin", "TX", "78701", null)));

            List<String> actual = new ArrayList<>();
            for (TaxStubServer.Request r : server.requests()) {
                actual.add("REQ " + r.method() + " " + r.path());
                actual.add("AUTH " + nz(r.header("Authorization")));
                actual.add("ACCEPT " + nz(r.header("Accept")));
                actual.add("TYPE " + nz(r.header("Content-Type")));
                actual.add("BODY " + canonical(r.body()));
            }
            List<String> golden = resource("easypost/wire-golden.txt")
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .map(l -> l.equals("BODY") ? "BODY " : l)
                    .toList();
            assertThat(actual).containsExactlyElementsOf(golden);
        }
    }

    static String canonical(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        return SORTED.writeValueAsString(SORTED.treeToValue(SORTED.readTree(body), Object.class));
    }

    static String nz(String s) {
        return s == null ? "-" : s;
    }

    static String resource(String name) {
        try (InputStream in = EasyPostWireParityTest.class.getResourceAsStream("/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
