package com.yuanyuan.testplugin.supplymemory;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.tck.supply.SupplierProviderTck;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 内存供应商的契约测试（S2 验收：TCK 能对一个内存实现跑通）：故障钩子全部支持，没有用例跳过。 */
class InMemorySupplierProviderTckTest extends SupplierProviderTck {

    private static final String SECRET = "whsec_memory_tck";
    private static final byte[] BODY =
            "messageId=m-1\ntype=STOCK\nat=2026-11-17T00:00:00Z\nvariant=V-RED\navailable=7\n"
                    .getBytes(StandardCharsets.UTF_8);

    @Override
    protected List<PurchaseLine> sampleLines() {
        return List.of(new PurchaseLine("1", "V-RED", 2, Money.usd("3.00"), Map.of()));
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("webhookSecret", SECRET);
    }

    @Override
    protected Optional<Map<String, String>> faultSettings(Fault fault) {
        return Optional.of(
                switch (fault) {
                    case RATE_LIMITED -> Map.of("fault", "RATE_LIMITED");
                    case SERVER_ERROR -> Map.of("fault", "SERVER_ERROR");
                    case AUTH_FAILED -> Map.of("fault", "AUTH_FAILED");
                    case SUBMIT_UNKNOWN_AFTER_CREATE -> Map.of("fault.submit", "UNKNOWN_AFTER_CREATE");
                    case SUBMIT_UNKNOWN_BEFORE_CREATE -> Map.of("fault.submit", "UNKNOWN_BEFORE_CREATE");
                });
    }

    @Override
    protected Optional<RawWebhook> signedWebhook() {
        return Optional.of(new RawWebhook(
                Map.of(MemoryWebhooks.SIGNATURE_HEADER, MemoryWebhooks.sign(SECRET, BODY)), BODY, Instant.EPOCH));
    }

    @Override
    protected Optional<RawWebhook> badlySignedWebhook() {
        return Optional.of(new RawWebhook(Map.of(MemoryWebhooks.SIGNATURE_HEADER, "00"), BODY, Instant.EPOCH));
    }
}
