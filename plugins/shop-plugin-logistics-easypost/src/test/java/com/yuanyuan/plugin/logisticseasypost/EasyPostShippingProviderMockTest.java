package com.yuanyuan.plugin.logisticseasypost;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.Parcel;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOptions;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingCapability;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.TrackStatus;
import com.yuanyuan.spi.logistics.VoidStatus;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

/**
 * 接入包对本地模拟服务 easypost-mock（从 deploy/docker/easypost-mock 构建镜像）的契约测试：报价比价、购买面单、重复购买、可预测失败（余额不足 402、
 * 地址无效 422、承运商拒收、无报价）、作废、轨迹订阅与查询、交接单降级、服务端下载面单。平台 SPI 计划 M3：由平台 {@code EasyPostMockAdapterTest}
 * 搬来，用例与断言不变；面单被拒从 {@code BizException(CHANNEL_LOGISTICS_LABEL_REJECTED, details.reason)} 换成契约的
 * {@link ShipmentOutcome.Rejected}（在比价上是 {@code BUSINESS_REJECTED} 带原因码），渠道不可用换成契约分类。
 */
class EasyPostShippingProviderMockTest {

    @SuppressWarnings("resource")
    static final GenericContainer<?> MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-easypost-mock-test", false)
                    .withFileFromPath(
                            ".", Path.of("../../deploy/docker/easypost-mock").toAbsolutePath()))
            .withExposedPorts(12112)
            .waitingFor(Wait.forHttp("/_mock/health"));

    static final EasyPostShippingProvider provider = new EasyPostShippingProvider();
    static CallContext ctx;

    @BeforeAll
    static void start() {
        MOCK.start();
        ctx = EasyPostFixtures.ctx(
                java.util.Map.of("apiKey", "mock_easypost_key", "webhookSecret", "whsec"),
                java.util.Map.of(
                        "base-url",
                        "http://" + MOCK.getHost() + ":" + MOCK.getMappedPort(12112),
                        "carrier-mapping",
                        "{\"USPS\":\"USPS\",\"UPS\":\"UPS\"}"));
    }

    static ShippingParty to(String zip) {
        return new ShippingParty(
                "Jane Doe", null, new Address("1 Main St", null, "Austin", "TX", zip, "US"), "5125550100", null, true);
    }

    static final ShippingParty FROM = new ShippingParty(
            "Shipping Dept",
            "Yuanyuan",
            new Address("7901 Oakport St", null, "Oakland", "CA", "94621", "US"),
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

    static PurchasedLabel buy(CreateShipmentRequest r) {
        ShipmentOutcome o = provider.labels().orElseThrow().createShipment(ctx, r);
        assertThat(o).isInstanceOf(ShipmentOutcome.Purchased.class);
        return ((ShipmentOutcome.Purchased) o).label();
    }

    @Test
    void quoteBuyVoidAndTrack() {
        var labels = provider.labels().orElseThrow();
        var tracking = provider.tracking().orElseThrow();
        var rates = provider.rates()
                .orElseThrow()
                .quote(ctx, draft("78701", "20", List.of("USPS_GROUND_ADVANTAGE", "UPS_GROUND")));
        // 20 oz → 2 lb：USPS 4.50 + 1.20 = 5.70；UPS 11.00 + 0.70 = 11.70
        assertThat(rates).extracting(r -> r.serviceLevel()).containsExactly("USPS_GROUND_ADVANTAGE", "UPS_GROUND");
        assertThat(rates.getFirst().rate().toPlainString()).isEqualTo("5.70");
        assertThat(rates.getFirst().estDays()).isEqualTo(3);

        var bought = buy(new CreateShipmentRequest(
                "D1#1", draft("78701", "20", null), rates.getFirst().rateId(), "PDF", "D1"));
        assertThat(bought.trackingNo()).startsWith("9400").hasSize(22);
        assertThat(bought.carrierCode()).isEqualTo("USPS");
        assertThat(bought.postage().toPlainString()).isEqualTo("5.70");
        assertThat(bought.labelUrl()).contains("/labels/pl_");
        assertThat(labels.findPurchased(ctx, bought.providerShipmentId()))
                .hasValueSatisfying(r -> assertThat(r.trackingNo()).isEqualTo(bought.trackingNo()));
        assertThat(labels.findPurchased(ctx, "shp_missing")).isEmpty();
        assertThat(labels.downloadLabel(ctx, bought.labelUrl())).startsWith("%PDF".getBytes());

        // 重复购买同一 rate：承运商拒绝（SHIPMENT.POSTAGE.EXISTS），由渠道服务的幂等登记避免走到这里
        assertThat(labels.createShipment(
                        ctx,
                        new CreateShipmentRequest(
                                "D1#1",
                                draft("78701", "20", null),
                                rates.getFirst().rateId(),
                                "PDF",
                                "D1")))
                .isInstanceOf(ShipmentOutcome.Rejected.class);

        // 未扫描可作废；重复作废视为已提交
        assertThat(labels.voidShipment(ctx, bought.providerShipmentId()).status())
                .isEqualTo(VoidStatus.SUBMITTED);
        assertThat(labels.voidShipment(ctx, bought.providerShipmentId()).status())
                .isEqualTo(VoidStatus.SUBMITTED);

        var events = tracking.query(ctx, "USPS", bought.trackingNo());
        assertThat(events).extracting(e -> e.status()).containsExactly(TrackStatus.PRE_TRANSIT);
        tracking.subscribe(ctx, "USPS", "EZ4000000004");
        assertThat(tracking.query(ctx, "USPS", "EZ4000000004"))
                .extracting(e -> e.status())
                .containsExactly(TrackStatus.DELIVERED);
        assertThat(tracking.query(ctx, null, "1ZSELF00000000001"))
                .first()
                .satisfies(e -> assertThat(e.carrierCode()).isEqualTo("UPS"));

        // 模拟服务没有 scan_forms：返回空引用
        var handover = provider.handover().orElseThrow().createHandover(ctx, List.of(bought.providerShipmentId()));
        assertThat(handover.providerHandoverId()).isNull();
        assertThat(provider.carriers()).contains("USPS", "UPS");
        assertThat(provider.descriptor().code()).isEqualTo("easypost");
        assertThat(provider.descriptor().declares(ShippingCapability.LABEL.name()))
                .isTrue();
    }

    @Test
    void oneStepBuyAndReturnLabel() {
        var r = buy(new CreateShipmentRequest(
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
        assertThat(reason(() -> provider.labels()
                        .orElseThrow()
                        .createShipment(
                                ctx, new CreateShipmentRequest("F1#1", draft("00402", "10", null), null, "PDF", "F1"))))
                .isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(reason(() -> {
                    provider.rates().orElseThrow().quote(ctx, draft("00422", "10", null));
                    return null;
                }))
                .isEqualTo("ADDRESS_INVALID");
        assertThat(reason(() -> provider.labels()
                        .orElseThrow()
                        .createShipment(
                                ctx, new CreateShipmentRequest("F2#1", draft("00666", "10", null), null, "PDF", "F2"))))
                .isEqualTo("CARRIER_REJECTED");
        assertThat(reason(() -> provider.labels()
                        .orElseThrow()
                        .createShipment(
                                ctx,
                                new CreateShipmentRequest("F3#1", draft("78701", "3000", null), null, "PDF", "F3"))))
                .isEqualTo("NO_RATE");
        assertThatThrownBy(() -> provider.rates()
                        .orElseThrow()
                        .quote(
                                EasyPostFixtures.ctx(
                                        java.util.Map.of(), java.util.Map.of("base-url", "http://127.0.0.1:1")),
                                draft("78701", "10", null)))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE));
    }

    /** 被拒的原因：购买为 {@link ShipmentOutcome.Rejected}，比价为 BUSINESS_REJECTED 带原因码。 */
    static String reason(Supplier<ShipmentOutcome> r) {
        try {
            ShipmentOutcome o = r.get();
            assertThat(o).isInstanceOf(ShipmentOutcome.Rejected.class);
            return ((ShipmentOutcome.Rejected) o).reason();
        } catch (SpiException e) {
            assertThat(e.kind()).isEqualTo(SpiException.Kind.BUSINESS_REJECTED);
            return e.reasonCode().orElse(null);
        }
    }
}
