package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.tck.supply.SupplierProviderTck;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;

/** 货源 TCK（平台 SPI 计划 S5）：对进程内 {@link CjStubServer} 跑，故障钩子全部支持，目标 0 跳过。 */
class CjSupplierProviderTckTest extends SupplierProviderTck {

    private final CjStubServer stub = new CjStubServer();

    @AfterAll
    void stopStub() {
        stub.close();
    }

    @Override
    protected List<PurchaseLine> sampleLines() {
        return List.of(new PurchaseLine("1", "V-TCK-1", 2, Money.usd("4.50"), Map.of()));
    }

    @Override
    protected Map<String, String> settings() {
        return Map.of(
                "base-url", stub.baseUrl(),
                "qps", "1000",
                "logistic-name", "USPS+",
                "sandbox", "true",
                "read-timeout-ms", "5000");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", CjStubServer.API_KEY, "openId", CjStubServer.OPEN_ID);
    }

    @Override
    protected Optional<Map<String, String>> faultSettings(Fault fault) {
        Map<String, String> m = new HashMap<>();
        m.put(
                "base-url",
                stub.faultBaseUrl(
                        switch (fault) {
                            case RATE_LIMITED -> "RATE";
                            case SERVER_ERROR -> "SERVER";
                            case AUTH_FAILED -> "AUTH";
                            case SUBMIT_UNKNOWN_AFTER_CREATE -> "AFTER";
                            case SUBMIT_UNKNOWN_BEFORE_CREATE -> "BEFORE";
                        }));
        m.put("read-timeout-ms", "400");
        return Optional.of(m);
    }

    @Override
    protected Optional<RawWebhook> signedWebhook() {
        byte[] body = orderMessage().getBytes(StandardCharsets.UTF_8);
        return Optional.of(
                new RawWebhook(Map.of("sign", CjSignature.sign(body, CjStubServer.OPEN_ID)), body, Instant.now()));
    }

    @Override
    protected Optional<RawWebhook> badlySignedWebhook() {
        byte[] body = orderMessage().getBytes(StandardCharsets.UTF_8);
        return Optional.of(
                new RawWebhook(Map.of("sign", CjSignature.sign(body, "another-open-id")), body, Instant.now()));
    }

    static String orderMessage() {
        return "{\"messageId\":\"msg-tck-1\",\"type\":\"ORDER\",\"messageType\":\"UPDATE\",\"params\":{"
                + "\"cjOrderId\":\"CJ-TCK-1\",\"orderNumber\":\"PO-TCK-WEBHOOK\",\"orderStatus\":\"SHIPPED\","
                + "\"trackNumber\":\"9400111\",\"trackingProvider\":\"USPS\",\"updateDate\":\"2026-11-19T10:00:00+08:00\"}}";
    }
}
