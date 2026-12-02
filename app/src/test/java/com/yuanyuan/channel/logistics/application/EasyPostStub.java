package com.yuanyuan.channel.logistics.application;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.logistics.infrastructure.CarrierMappingRow;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 物流熔断测试用的「EasyPost」（JDK HttpServer，设了线程池；平台 SPI 计划 M3）：按开关应答比价、购买、查已购、作废、轨迹、交接与地址校验，记下各类请求次数。
 * 以及装好真实运行时（{@code target/payment-plugins} 里由正式产物 zip 解压的 {@code logistics-easypost}）的 {@link ApplicationContextRunner}。
 */
final class EasyPostStub implements AutoCloseable {

    static final String BOUGHT = "{\"id\":\"shp_1\",\"tracking_code\":\"TRK1\",\"postage_label\":{\"label_url\":"
            + "\"http://label\",\"label_file_type\":\"application/pdf\"},"
            + "\"selected_rate\":{\"carrier\":\"USPS\",\"service\":\"Ground\",\"rate\":\"5.00\"}}";
    static final String NOT_BOUGHT = "{\"id\":\"shp_1\",\"postage_label\":null}";
    static final String SHIPMENT = "{\"id\":\"shp_1\",\"rates\":[{\"id\":\"rate_1\",\"carrier\":\"USPS\","
            + "\"service\":\"GroundAdvantage\",\"rate\":\"5.00\",\"delivery_days\":3}]}";
    static final String ADDRESS_OK = "{\"street1\":\"1 MAIN ST\",\"city\":\"CITY\",\"state\":\"CA\",\"zip\":\"90001\","
            + "\"country\":\"US\",\"verifications\":{\"delivery\":{\"success\":true,\"errors\":[]}}}";

    /** 渠道整体不可用（5xx）。 */
    volatile boolean down;
    /** 渠道已买到、回复丢了（购买返回 5xx，但之后查已购能查到）。 */
    volatile boolean timeoutAfterBuying;

    volatile boolean purchased;
    /** 承运商拒收（422）。 */
    volatile boolean rejects;
    /** 地址校验的应答。 */
    volatile int addressStatus = 200;

    volatile String addressBody = ADDRESS_OK;

    final AtomicInteger buys = new AtomicInteger();
    final AtomicInteger quotes = new AtomicInteger();
    final AtomicInteger lookups = new AtomicInteger();
    final AtomicInteger voids = new AtomicInteger();
    final AtomicInteger trackers = new AtomicInteger();
    final AtomicInteger addresses = new AtomicInteger();

    private final HttpServer http;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    EasyPostStub() {
        try {
            http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        http.setExecutor(executor);
        http.createContext("/", this::handle);
        http.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    private void handle(HttpExchange ex) throws IOException {
        ex.getRequestBody().readAllBytes();
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        int status = 200;
        String body;
        if (path.equals("/v2/addresses")) {
            addresses.incrementAndGet();
            status = addressStatus;
            body = addressBody;
        } else if (path.equals("/v2/shipments")) {
            quotes.incrementAndGet();
            status = down ? 503 : 200;
            body = down ? "{}" : SHIPMENT;
        } else if (path.endsWith("/buy")) {
            buys.incrementAndGet();
            if (rejects) {
                status = 422;
                body = "{\"error\":{\"code\":\"SHIPMENT.POSTAGE.FAILURE\"}}";
            } else if (timeoutAfterBuying) {
                purchased = true;
                status = 504;
                body = "{}";
            } else if (down) {
                status = 503;
                body = "{}";
            } else {
                purchased = true;
                body = BOUGHT;
            }
        } else if (method.equals("GET") && path.startsWith("/v2/shipments/")) {
            lookups.incrementAndGet();
            body = purchased ? BOUGHT : NOT_BOUGHT;
        } else if (path.endsWith("/refund")) {
            voids.incrementAndGet();
            status = down ? 503 : 200;
            body = "{\"refund_status\":\"submitted\"}";
        } else if (path.equals("/v2/trackers")) {
            trackers.incrementAndGet();
            status = down ? 503 : 200;
            body = "{\"tracking_code\":\"TRK\",\"carrier\":\"USPS\",\"tracking_details\":[]}";
        } else if (path.startsWith("/files/")) {
            body = "%";
        } else {
            status = 404;
            body = "{\"error\":{\"code\":\"NOT_FOUND\"}}";
        }
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
        if (out.length > 0) {
            ex.getResponseBody().write(out);
        }
        ex.close();
    }

    @Override
    public void close() {
        http.stop(0);
        executor.shutdownNow();
    }

    /**
     * 真实运行时 + 从 zip 解压的接入包；熔断参数同迁移前的测试：1 分钟窗口、50%、至少 4 次、打开 {@code openWait}、半开试探 2 次（{@code easypost} 与
     * {@code easypost-address} 各一组）。
     */
    static ApplicationContextRunner runtime(Path workDir, String baseUrl, Duration openWait, String... extra) {
        ApplicationContextRunner r = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "shop.spi.plugins-dir="
                                + Path.of("target/payment-plugins").toAbsolutePath(),
                        "shop.spi.work-dir=" + workDir,
                        "shop.biz.identities[vsmall.2c].capabilities.logistics.providers[0]=easypost",
                        "shop.biz.identities[vsmall.2c].capabilities.logistics.settings.easypost.connection=easypost-main",
                        "shop.biz.connections.easypost-main.provider=easypost",
                        "shop.biz.connections.easypost-main.credentials.apiKey=env:EASYPOST_TEST_KEY",
                        "shop.biz.connections.easypost-main.credentials.webhookSecret=env:EASYPOST_TEST_WHSEC",
                        "shop.biz.connections.easypost-main.settings.base-url=" + baseUrl,
                        "shop.biz.connections.easypost-main.settings.read-timeout=PT2S",
                        "shop.biz.default-connections.logistics.easypost=easypost-main",
                        "EASYPOST_TEST_KEY=mock_easypost_key",
                        "EASYPOST_TEST_WHSEC=whsec",
                        "shop.channel.breaker.easypost.window=PT1M",
                        "shop.channel.breaker.easypost.failure-rate=50",
                        "shop.channel.breaker.easypost.minimum-calls=4",
                        "shop.channel.breaker.easypost.open-wait=" + openWait,
                        "shop.channel.breaker.easypost.half-open-calls=2",
                        "shop.channel.breaker.easypost-address.window=PT1M",
                        "shop.channel.breaker.easypost-address.failure-rate=50",
                        "shop.channel.breaker.easypost-address.minimum-calls=4",
                        "shop.channel.breaker.easypost-address.open-wait=" + openWait,
                        "shop.channel.breaker.easypost-address.half-open-calls=2");
        return extra.length == 0 ? r : r.withPropertyValues(extra);
    }

    /** 承运商映射（同 carrier_mapping 表的 USPS、UPS 两行）。 */
    static CarrierMappingSettings mappings() {
        return new CarrierMappingSettings(
                provider -> {
                    CarrierMappingRow usps = new CarrierMappingRow();
                    usps.carrierCode = "USPS";
                    usps.providerCarrierCode = "USPS";
                    CarrierMappingRow ups = new CarrierMappingRow();
                    ups.carrierCode = "UPS";
                    ups.providerCarrierCode = "UPS";
                    return List.of(usps, ups);
                },
                Clock.systemUTC());
    }
}
