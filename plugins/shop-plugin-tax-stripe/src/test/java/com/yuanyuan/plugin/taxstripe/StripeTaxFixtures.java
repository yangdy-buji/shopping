package com.yuanyuan.plugin.taxstripe;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tax.TaxCalculationLine;
import com.yuanyuan.spi.tax.TaxCalculationRequest;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 包测试的数据：与平台旧测试 TaxFixtures 同一组地址与分组（CA 仓发 Denver，A 1 件 74.28、B 2 件 30.00 减 2.14）。 */
final class StripeTaxFixtures {

    static final Address DENVER = new Address("1 Main St", null, "Denver", "CO", "80202", "US");
    static final Address CA_WAREHOUSE = new Address("10 Dock Rd", null, "Ontario", "CA", "91761", "US");

    private StripeTaxFixtures() {}

    /** 平台把优惠扣掉后传应税金额：B = 30.00 − 2.14 = 27.86。 */
    static TaxCalculationRequest caGroup() {
        return new TaxCalculationRequest(
                "1-CA",
                "USD",
                DENVER,
                CA_WAREHOUSE,
                List.of(
                        new TaxCalculationLine("A", Quantity.of(1), Money.usd("74.28"), "txcd_99999999"),
                        new TaxCalculationLine("B", Quantity.of(2), Money.usd("27.86"), "txcd_99999999")),
                Money.usd("6.50"));
    }

    static CallContext ctx(String baseUrl) {
        return ctx(baseUrl, "1", "PT1.5S");
    }

    static CallContext ctx(String baseUrl, String retries, String timeout) {
        return TaxEngineProviderTck.callContext(
                Map.of("apiKey", "sk_test_wire"), Map.of("base-url", baseUrl, "retries", retries, "timeout", timeout));
    }

    static String resource(String name) {
        try (InputStream in = StripeTaxFixtures.class.getResourceAsStream("/stripe/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
