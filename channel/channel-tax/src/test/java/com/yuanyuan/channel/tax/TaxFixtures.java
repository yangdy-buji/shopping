package com.yuanyuan.channel.tax;

import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 测试数据：收货地址与两个分组（CA 仓、NJ 仓）。 */
public final class TaxFixtures {

    public static final TaxAddress DENVER = new TaxAddress("1 Main St", null, "Denver", "CO", "80202", "US");
    public static final TaxAddress CA_WAREHOUSE = new TaxAddress("10 Dock Rd", null, "Ontario", "CA", "91761", "US");
    public static final TaxAddress NJ_WAREHOUSE = new TaxAddress("20 Pier St", null, "Edison", "NJ", "08817", "US");

    private TaxFixtures() {}

    public static TaxLine line(String ref, int qty, String amount, String discount) {
        return new TaxLine(
                ref,
                Quantity.of(qty),
                Money.usd(amount),
                discount == null ? null : Money.usd(discount),
                "txcd_99999999");
    }

    public static TaxGroup caGroup() {
        return new TaxGroup(
                "1-CA",
                CA_WAREHOUSE,
                List.of(line("A", 1, "74.28", null), line("B", 2, "30.00", "2.14")),
                Money.usd("6.50"));
    }

    public static TaxGroup njGroup() {
        return new TaxGroup("1-NJ", NJ_WAREHOUSE, List.of(line("C", 3, "92.85", null)), Money.usd("4.49"));
    }

    public static TaxRequest request(TaxAddress shipTo, TaxGroup... groups) {
        return new TaxRequest("CONFIRM", "USD", shipTo, List.of(groups));
    }

    public static String resource(String name) {
        try (InputStream in = TaxFixtures.class.getResourceAsStream("/stripe/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
