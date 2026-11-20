package com.yuanyuan.plugin.supplycj;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.CancelOutcome;
import com.yuanyuan.spi.supply.CancelReason;
import com.yuanyuan.spi.supply.CatalogQuery;
import com.yuanyuan.spi.supply.ClaimStatus;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.VerifiedMessage;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 错误分类、积分与限流、币种、webhook 解析、取消、目录与健康。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CjSupplierProviderTest {

    final CjStubServer stub = new CjStubServer();
    final CjSupplierProvider provider = new CjSupplierProvider();

    @AfterAll
    void close() {
        stub.close();
    }

    @ParameterizedTest
    @CsvSource({
        "200,1600200,false,RATE_LIMITED",
        "429,429,false,RATE_LIMITED",
        "200,1600201,false,QUOTA_EXHAUSTED",
        "200,16900500,true,QUOTA_EXHAUSTED",
        "200,1600014,true,ACCOUNT_SUSPENDED",
        "200,1600001,false,AUTH_FAILED",
        "401,401,false,AUTH_FAILED",
        "200,1601000,false,AUTH_FAILED",
        "500,500,false,RETRYABLE",
        "500,500,true,UNKNOWN_OUTCOME",
        "200,1600000,true,UNKNOWN_OUTCOME",
        "200,1600301,false,RETRYABLE",
        "200,1600100,true,RETRYABLE",
        "200,1603100,false,INVALID_REQUEST",
        "200,1600300,true,INVALID_REQUEST",
        "200,1603001,true,INVALID_REQUEST"
    })
    void errorsAreClassified(int http, int code, boolean write, SpiException.Kind kind) {
        SpiException e = CjErrors.classify("op", http, code, null, write);
        assertThat(e.kind()).isEqualTo(kind);
        assertThat(e.getMessage()).doesNotContain("Jane");
        if (kind == SpiException.Kind.RATE_LIMITED) {
            assertThat(e.retryAfter()).isPresent();
        }
        if (code == 1603100) {
            assertThat(e.reasonCode()).contains(SupplyReasons.NOT_FOUND);
        }
    }

    @Test
    void pointsBudgetRefusalThrowsQuotaExhaustedWithoutSendingTheRequest() {
        CallBudget none = new CallBudget() {
            @Override
            public boolean tryAcquire(String operation, long units) {
                return units == 0;
            }

            @Override
            public void recordCost(String operation, Money cost) {}
        };
        var ctx = CjTestContexts.ctx(stub, none);
        stub.server.clear();
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.catalog().orElseThrow().search(ctx, new CatalogQuery("lamp", "", 1, 20)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
        assertThat(stub.count("product/listV2")).isZero();
    }

    @Test
    void pacingWaitsUpToMaxPaceAndOtherwiseThrowsRateLimitedWithoutSending() {
        // qps 1：换 token 与查余额是两个请求，第二个等约 1 秒（≤ max-pace-ms 2 秒）后发出
        var ok = TckCallContexts.of(
                "cj-qps-" + UUID.randomUUID(),
                Map.of("apiKey", CjStubServer.API_KEY),
                CjTestContexts.settings(stub, "qps", "1"),
                new TckCallContexts.MapTokenCache());
        long t0 = System.nanoTime();
        assertThat(provider.payment().orElseThrow().balance(ok).available().isPositive())
                .isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isGreaterThan(Duration.ofMillis(700));

        // qps 0.4：下一个令牌要等 2.5 秒 > 2 秒 → RATE_LIMITED，查余额的请求没有发出
        var slow = TckCallContexts.of(
                "cj-qps-" + UUID.randomUUID(),
                Map.of("apiKey", CjStubServer.API_KEY),
                CjTestContexts.settings(stub, "qps", "0.4"),
                new TckCallContexts.MapTokenCache());
        stub.server.clear();
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payment().orElseThrow().balance(slow));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RATE_LIMITED);
        assertThat(e.retryAfter()).hasValueSatisfying(d -> assertThat(d).isGreaterThan(Duration.ofSeconds(2)));
        assertThat(stub.requests()).extracting(r -> r.pathOnly()).noneMatch(x -> x.endsWith("getBalance"));
    }

    @Test
    void nonUsdAmountsAreRejectedAsInvalidModels() {
        stub.currency = "CNY";
        try {
            SpiException e = catchThrowableOfType(
                    SpiException.class,
                    () -> provider.catalog().orElseThrow().getProduct(CjTestContexts.ctx(stub), "P-1"));
            assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(e.reasonCode()).contains(SupplyReasons.MODEL_INVALID);
        } finally {
            stub.currency = "USD";
        }
    }

    @Test
    void productDetailCarriesWeightDimsHsCodeAndImages() {
        var p = provider.catalog()
                .orElseThrow()
                .getProduct(CjTestContexts.ctx(stub), "P-1")
                .orElseThrow();
        assertThat(p.images()).hasSize(2);
        assertThat(p.attributes()).containsEntry("hsCode", "9405400000").containsEntry("productProEnSet", "ELECTRONIC");
        assertThat(p.attributes().get("imageUrls")).contains("a.jpg", "b.jpg");
        assertThat(p.variants()).singleElement().satisfies(v -> {
            assertThat(v.weightGrams()).isEqualTo(350);
            assertThat(v.cost()).isEqualTo(Money.usd("4.50"));
            assertThat(v.attributes()).containsEntry("dimsMm", "200x120x81").containsEntry("hsCode", "9405400000");
        });
        assertThat(provider.catalog().orElseThrow().getProduct(CjTestContexts.ctx(stub), "P-404"))
                .isEmpty();
    }

    @Test
    void searchMarksResultsBeyondTheCjRecordCap() {
        var page =
                provider.catalog().orElseThrow().search(CjTestContexts.ctx(stub), new CatalogQuery("lamp", "", 1, 100));
        assertThat(page.items()).singleElement().satisfies(i -> {
            assertThat(i.attributes()).containsEntry("catalogTruncated", "true");
            assertThat(i.images()).hasSize(1);
        });
        assertThat(page.hasMore()).isTrue();
    }

    @Test
    void stockKeepsOnlyCjInventoryOfTheShipFromCountry() {
        var levels = provider.inventory().orElseThrow().queryStock(CjTestContexts.ctx(stub), List.of("V-1"));
        assertThat(levels).singleElement().satisfies(l -> {
            assertThat(l.available()).isEqualTo(40);
            assertThat(l.warehouseCode()).isEqualTo("US West");
        });
    }

    @Test
    void cancelDeletesBeforeConfirmLetsUnpaidExpireAndRefusesPaid() {
        var ctx = CjTestContexts.ctx(stub);
        var req = CjTestContexts.po("PO-C-" + UUID.randomUUID().toString().substring(0, 6), "V-9");
        SubmitOutcome created = provider.orders().submit(ctx, req, AdapterState.EMPTY);
        var ref = com.yuanyuan.spi.supply.SupplierOrderRef.of(
                CjState.of(created.state()).cjOrderId(), req.purchaseOrderNo());
        assertThat(provider.orders()
                        .cancel(ctx, ref, CancelReason.CUSTOMER_REQUEST)
                        .result())
                .isEqualTo(CancelOutcome.Result.CANCELLED);
        assertThat(stub.orders.get(ref.supplierOrderId()).get("orderStatus").asString())
                .isEqualTo("CANCELLED");

        stub.orders.get(ref.supplierOrderId()).put("orderStatus", "UNPAID");
        assertThat(provider.orders()
                        .cancel(ctx, ref, CancelReason.CUSTOMER_REQUEST)
                        .result())
                .isEqualTo(CancelOutcome.Result.CANCELLED);
        stub.orders.get(ref.supplierOrderId()).put("orderStatus", "UNSHIPPED");
        assertThat(provider.orders()
                        .cancel(ctx, ref, CancelReason.CUSTOMER_REQUEST)
                        .result())
                .isEqualTo(CancelOutcome.Result.REFUSED);
    }

    @Test
    void healthIsDownWithoutCredentialsAndUpWithThem() {
        var none = TckCallContexts.of(Map.of(), CjTestContexts.settings(stub));
        stub.server.clear();
        assertThat(provider.health(none).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(stub.requests()).isEmpty();
        HealthStatus up = provider.health(CjTestContexts.ctx(stub));
        assertThat(up.state()).isEqualTo(HealthStatus.State.UP);
        assertThat(up.detail()).contains("sandbox=true");
        assertThat(provider.health(CjTestContexts.ctx(stub, "base-url", stub.faultBaseUrl("SUSPENDED")))
                        .detail())
                .contains("1600014");
    }

    // ---------------------------------------------------------------- webhook 解析

    List<SupplierEvent> parse(String json) {
        var ctx = CjTestContexts.ctx(stub);
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        VerifiedMessage m = provider.webhooks()
                .orElseThrow()
                .verify(
                        ctx,
                        new RawWebhook(
                                Map.of("sign", CjSignature.sign(body, CjStubServer.OPEN_ID)), body, Instant.now()));
        return provider.webhooks().orElseThrow().parse(ctx, m);
    }

    @Test
    void orderMessageWithAnOriginalIdCarriesThePreviousSupplierOrderId() {
        List<SupplierEvent> ev = parse(
                "{\"messageId\":\"o1\",\"type\":\"ORDER\",\"params\":{\"cjOrderId\":\"CJ-NEW\","
                        + "\"originalOrderId\":\"CJ-OLD\",\"orderNumber\":\"PO-1\",\"orderStatus\":\"UNSHIPPED\",\"subStatus\":\"PENDING\"}}");
        assertThat(ev).singleElement().isInstanceOfSatisfying(SupplierEvent.OrderStatusChanged.class, o -> {
            assertThat(o.ref().supplierOrderId()).isEqualTo("CJ-NEW");
            assertThat(o.ref().purchaseOrderNo()).isEqualTo("PO-1");
            assertThat(o.ref().attributes()).containsEntry("previousSupplierOrderId", "CJ-OLD");
            assertThat(o.status()).isEqualTo(SupplierOrderStatus.ACCEPTED);
        });
    }

    @Test
    void shippedOrderMessageAlsoReportsTheShipment() {
        List<SupplierEvent> ev = parse(
                "{\"messageId\":\"o2\",\"type\":\"ORDER\",\"params\":{\"cjOrderId\":\"CJ-1\","
                        + "\"orderNumber\":\"PO-2\",\"orderStatus\":\"SHIPPED\",\"trackNumber\":\"T1\",\"trackingProvider\":\"USPS\"}}");
        assertThat(ev).hasSize(2);
        assertThat(ev.get(1)).isInstanceOfSatisfying(SupplierEvent.ShipmentUpdated.class, s -> {
            assertThat(s.shipment().trackingNo()).isEqualTo("T1");
            assertThat(s.shipment().carrierName()).isEqualTo("USPS");
        });
    }

    @Test
    void splitLogisticStockVariantDisputeAndWalletMessagesAreParsed() {
        assertThat(
                        parse(
                                "{\"messageId\":\"s1\",\"type\":\"ORDERSPLIT\",\"params\":{\"originalOrderId\":\"CJ-A\","
                                        + "\"orderNumber\":\"PO-3\",\"splitOrderList\":[{\"orderId\":\"CJ-A1\"},{\"orderCode\":\"CJ-A2\"}]}}"))
                .singleElement()
                .isInstanceOfSatisfying(SupplierEvent.OrderSplit.class, s -> {
                    assertThat(s.original().supplierOrderId()).isEqualTo("CJ-A");
                    assertThat(s.parts()).extracting(r -> r.supplierOrderId()).containsExactly("CJ-A1", "CJ-A2");
                });
        assertThat(parse("{\"messageId\":\"l1\",\"type\":\"LOGISTIC\",\"params\":{\"orderId\":\"CJ-B\","
                        + "\"storeOrderNumbers\":[\"PO-4\"],\"trackingNumber\":\"T2\",\"oldTrackingNumber\":\"T1\","
                        + "\"logisticName\":\"CJPacket\"}}"))
                .singleElement()
                .isInstanceOfSatisfying(SupplierEvent.ShipmentUpdated.class, s -> {
                    assertThat(s.ref().purchaseOrderNo()).isEqualTo("PO-4");
                    assertThat(s.shipment().previousTrackingNo()).isEqualTo("T1");
                });
        assertThat(
                        parse(
                                "{\"messageId\":\"k1\",\"type\":\"STOCK\",\"params\":{\"V-1\":[{\"countryCode\":\"US\","
                                        + "\"areaEn\":\"US West\",\"cjInventoryNum\":12},{\"countryCode\":\"CN\",\"cjInventoryNum\":99}]}}"))
                .singleElement()
                .isInstanceOfSatisfying(
                        SupplierEvent.StockChanged.class,
                        s -> assertThat(s.levels())
                                .singleElement()
                                .satisfies(l -> assertThat(l.available()).isEqualTo(12)));
        assertThat(parse("{\"messageId\":\"v1\",\"type\":\"VARIANT\",\"params\":{\"vid\":\"V-1\",\"pid\":\"P-1\","
                        + "\"variantSellPrice\":\"5.10\"}}"))
                .hasSize(2)
                .anySatisfy(e -> assertThat(e).isInstanceOf(SupplierEvent.CostChanged.class));
        assertThat(parse("{\"messageId\":\"d1\",\"type\":\"DISPUTE_INFO\",\"params\":{\"disputeId\":\"D1\","
                        + "\"businessDisputeId\":\"AS-1\",\"status\":\"4\"}}"))
                .singleElement()
                .isInstanceOfSatisfying(
                        SupplierEvent.ClaimUpdated.class,
                        c -> assertThat(c.status()).isEqualTo(ClaimStatus.COMPLETED));
        assertThat(parse("{\"messageId\":\"d2\",\"type\":\"DISPUTE\",\"params\":{\"disputeId\":\"D1\","
                        + "\"businessDisputeId\":\"AS-1\",\"status\":\"REJECTED\"}}"))
                .singleElement()
                .isInstanceOfSatisfying(
                        SupplierEvent.ClaimUpdated.class,
                        c -> assertThat(c.status()).isEqualTo(ClaimStatus.REJECTED));
        assertThat(
                        parse(
                                "{\"messageId\":\"w1\",\"type\":\"WALLET\",\"params\":{\"amount\":\"88.50\",\"freezeAmount\":\"1\"}}"))
                .singleElement()
                .isInstanceOfSatisfying(
                        SupplierEvent.WalletChanged.class,
                        w -> assertThat(w.balance().available()).isEqualTo(Money.usd("88.50")));
    }

    @Test
    void unknownTypesAndRegistrationTestsAreUnrecognized() {
        assertThat(parse("{\"messageId\":\"t1\",\"type\":\"TEST\",\"params\":{}}"))
                .singleElement()
                .isInstanceOf(SupplierEvent.Unrecognized.class);
        assertThat(CjWebhookPort.topic("ORDERSPLIT")).isEqualTo(EventTopic.ORDER);
        assertThat(CjWebhookPort.topic("DISPUTE_INFO")).isEqualTo(EventTopic.DISPUTE);
    }
}
