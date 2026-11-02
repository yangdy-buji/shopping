package com.yuanyuan.channel.logistics.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.Parcel;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentOptions;
import com.yuanyuan.channel.logistics.api.ShipmentDirection;
import com.yuanyuan.channel.logistics.api.StandardTrackStatus;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

/**
 * EasyPost 适配器对本地模拟服务 easypost-mock（从 deploy/docker/easypost-mock 构建镜像）的契约测试：
 * 报价比价、购买面单、重复购买、可预测失败（余额不足 402、地址无效 422、承运商拒收）、作废、轨迹订阅与查询、交接单降级、服务端下载面单。
 */
class EasyPostMockAdapterTest {

    @SuppressWarnings("resource")
    static final GenericContainer<?> MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-easypost-mock-test", false)
                    .withFileFromPath(
                            ".", Path.of("../../deploy/docker/easypost-mock").toAbsolutePath()))
            .withExposedPorts(12112)
            .waitingFor(Wait.forHttp("/_mock/health"));

    static EasyPostLogisticsProvider provider;
    static String base;

    @BeforeAll
    static void start() {
        MOCK.start();
        base = "http://" + MOCK.getHost() + ":" + MOCK.getMappedPort(12112);
        RestClient http = RestClient.builder()
                .baseUrl(base)
                .defaultHeaders(h -> h.setBasicAuth("mock_easypost_key", ""))
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        provider = new EasyPostLogisticsProvider(http, "whsec", "", p -> {
            CarrierMappingRow usps = new CarrierMappingRow();
            usps.carrierCode = "USPS";
            usps.providerCarrierCode = "USPS";
            CarrierMappingRow ups = new CarrierMappingRow();
            ups.carrierCode = "UPS";
            ups.providerCarrierCode = "UPS";
            return List.of(usps, ups);
        });
    }

    static PostalAddress to(String zip) {
        return new PostalAddress(
                "Jane Doe", null, "1 Main St", null, "Austin", "TX", zip, "US", "5125550100", null, true);
    }

    static final PostalAddress FROM = new PostalAddress(
            "Shipping Dept",
            "Yuanyuan",
            "7901 Oakport St",
            null,
            "Oakland",
            "CA",
            "94621",
            "US",
            "5105550100",
            null,
            false);

    static ShipmentDraft draft(String zip, String weightOz, List<String> candidates) {
        return new ShipmentDraft(
                FROM,
                to(zip),
                new Parcel(
                        new BigDecimal(weightOz),
                        new BigDecimal("9"),
                        new BigDecimal("6"),
                        new BigDecimal("3"),
                        "BOX_S"),
                ShipmentDirection.OUTBOUND,
                candidates,
                new ShipmentOptions(true, Money.usd("150.00"), "LITHIUM_ION_CONTAINED", false, "Leave at door please"));
    }

    @Test
    void quoteBuyVoidAndTrack() {
        var rates = provider.quote(draft("78701", "20", List.of("USPS_GROUND_ADVANTAGE", "UPS_GROUND")));
        // 20 oz → 2 lb：USPS 4.50 + 1.20 = 5.70；UPS 11.00 + 0.70 = 11.70
        assertThat(rates).extracting(r -> r.serviceLevel()).containsExactly("USPS_GROUND_ADVANTAGE", "UPS_GROUND");
        assertThat(rates.getFirst().rate().toPlainString()).isEqualTo("5.70");
        assertThat(rates.getFirst().estDays()).isEqualTo(3);

        var bought = provider.createShipment(new CreateShipmentCommand(
                "D1#1", draft("78701", "20", null), rates.getFirst().rateId(), "PDF", "D1"));
        assertThat(bought.trackingNo()).startsWith("9400").hasSize(22);
        assertThat(bought.carrierCode()).isEqualTo("USPS");
        assertThat(bought.postage().toPlainString()).isEqualTo("5.70");
        assertThat(bought.labelUrl()).contains("/labels/pl_");
        assertThat(provider.findPurchased(bought.providerShipmentId()))
                .hasValueSatisfying(r -> assertThat(r.trackingNo()).isEqualTo(bought.trackingNo()));
        assertThat(provider.findPurchased("shp_missing")).isEmpty();
        assertThat(provider.downloadLabel(bought.labelUrl())).startsWith("%PDF".getBytes());

        // 重复购买同一 rate：承运商拒绝（SHIPMENT.POSTAGE.EXISTS），由渠道服务的幂等登记避免走到这里
        assertThatThrownBy(() -> provider.createShipment(new CreateShipmentCommand(
                        "D1#1", draft("78701", "20", null), rates.getFirst().rateId(), "PDF", "D1")))
                .isInstanceOf(BizException.class);

        // 未扫描可作废；重复作废视为已提交
        assertThat(provider.voidShipment(bought.providerShipmentId()).status()).isEqualTo(VoidStatus.SUBMITTED);
        assertThat(provider.voidShipment(bought.providerShipmentId()).status()).isEqualTo(VoidStatus.SUBMITTED);

        var events = provider.queryTracking("USPS", bought.trackingNo());
        assertThat(events).extracting(e -> e.stdStatus()).containsExactly(StandardTrackStatus.PRE_TRANSIT);
        provider.subscribeTracking("USPS", "EZ4000000004");
        assertThat(provider.queryTracking("USPS", "EZ4000000004"))
                .extracting(e -> e.stdStatus())
                .containsExactly(StandardTrackStatus.DELIVERED);
        assertThat(provider.queryTracking(null, "1ZSELF00000000001"))
                .first()
                .satisfies(e -> assertThat(e.carrierCode()).isEqualTo("UPS"));

        // 模拟服务没有 scan_forms：返回空引用
        var handover = provider.createHandover(List.of(bought.providerShipmentId()));
        assertThat(handover.providerHandoverId()).isNull();
        assertThat(provider.capabilities().carrierCodes()).contains("USPS", "UPS");
        assertThat(provider.code()).isEqualTo("easypost");
    }

    @Test
    void oneStepBuyAndReturnLabel() {
        var r = provider.createShipment(new CreateShipmentCommand(
                "R1#1",
                new ShipmentDraft(
                        FROM,
                        to("78701"),
                        new Parcel(new BigDecimal("1300"), null, null, null, null),
                        ShipmentDirection.RETURN,
                        List.of("UPS_GROUND"),
                        null),
                null,
                "PDF",
                "R1"));
        assertThat(r.carrierCode()).isEqualTo("UPS");
        assertThat(r.trackingNo()).startsWith("1Z");
    }

    @Test
    void predictableFailuresAreMapped() {
        assertThat(reason(() -> provider.createShipment(
                        new CreateShipmentCommand("F1#1", draft("00402", "10", null), null, "PDF", "F1"))))
                .isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(reason(() -> provider.quote(draft("00422", "10", null)))).isEqualTo("ADDRESS_INVALID");
        assertThat(reason(() -> provider.createShipment(
                        new CreateShipmentCommand("F2#1", draft("00666", "10", null), null, "PDF", "F2"))))
                .isEqualTo("CARRIER_REJECTED");
        assertThat(reason(() -> provider.createShipment(
                        new CreateShipmentCommand("F3#1", draft("78701", "3000", null), null, "PDF", "F3"))))
                .isEqualTo("NO_RATE");
        assertThatThrownBy(() -> new EasyPostLogisticsProvider(
                                RestClient.create("http://127.0.0.1:1"), "", "", p -> List.of())
                        .quote(draft("78701", "10", null)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CHANNEL_LOGISTICS_UNAVAILABLE"));
    }

    static String reason(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BizException e) {
            assertThat(e.code()).isEqualTo("CHANNEL_LOGISTICS_LABEL_REJECTED");
            return String.valueOf(e.details().get("reason"));
        }
    }
}
