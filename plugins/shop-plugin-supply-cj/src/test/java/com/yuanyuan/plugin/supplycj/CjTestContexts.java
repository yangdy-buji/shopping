package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.ShipTo;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 包测试的上下文与样例采购单。 */
final class CjTestContexts {

    static final ShipTo SHIP_TO =
            new ShipTo("Jane Roe", "555-0100", "jane@example.test", "1 Main St", "", "Ontario", "CA", "91761", "US");

    private CjTestContexts() {}

    static Map<String, String> settings(CjStubServer stub, String... extra) {
        Map<String, String> m = new HashMap<>(
                Map.of("base-url", stub.baseUrl(), "qps", "1000", "logistic-name", "USPS+", "read-timeout-ms", "3000"));
        for (int i = 0; i + 1 < extra.length; i += 2) {
            if (extra[i + 1] == null) {
                m.remove(extra[i]);
            } else {
                m.put(extra[i], extra[i + 1]);
            }
        }
        return m;
    }

    static CallContext ctx(CjStubServer stub, String... extra) {
        return TckCallContexts.of(
                Map.of("apiKey", CjStubServer.API_KEY, "openId", CjStubServer.OPEN_ID), settings(stub, extra));
    }

    static CallContext ctx(CjStubServer stub, CallBudget budget, String... extra) {
        Clock clock = Clock.systemUTC();
        Map<String, String> creds = Map.of("apiKey", CjStubServer.API_KEY, "openId", CjStubServer.OPEN_ID);
        return new CallContext(
                BizContext.of("dropship.self.vsmall.2c"),
                new ConnectionRef("cj-budget-" + System.nanoTime(), "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(creds.get(name)),
                new TckCallContexts.MapTokenCache(),
                budget,
                settings(stub, extra),
                Deadline.after(clock, Duration.ofSeconds(30)),
                clock);
    }

    static PurchaseOrderRequest po(String no, String... vids) {
        List<PurchaseLine> lines = new java.util.ArrayList<>();
        for (int i = 0; i < vids.length; i++) {
            lines.add(new PurchaseLine(String.valueOf(i + 1), vids[i], 2, Money.usd("4.50"), Map.of()));
        }
        Money total = Money.usd("9.00").times(vids.length);
        return new PurchaseOrderRequest(
                no,
                FulfillmentMode.DROPSHIP_TO_CONSUMER,
                SHIP_TO,
                1,
                "US",
                Optional.empty(),
                lines,
                total,
                total.times(2),
                Optional.empty());
    }
}
