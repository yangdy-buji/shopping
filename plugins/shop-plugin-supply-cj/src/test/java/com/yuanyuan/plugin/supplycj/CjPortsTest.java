package com.yuanyuan.plugin.supplycj;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.ClaimLine;
import com.yuanyuan.spi.supply.ClaimRequest;
import com.yuanyuan.spi.supply.ClaimStatus;
import com.yuanyuan.spi.supply.ClaimType;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.QuoteRequest;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.TrackingStatus;
import java.net.URI;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** 索赔、轨迹、类目、运费、webhook 登记与余额端口。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CjPortsTest {

    final CjStubServer stub = new CjStubServer();
    final CjSupplierProvider provider = new CjSupplierProvider();

    @AfterAll
    void close() {
        stub.close();
    }

    SupplierOrderRef order() {
        var ctx = CjTestContexts.ctx(stub);
        var req = CjTestContexts.po("PO-P-" + UUID.randomUUID().toString().substring(0, 6), "V-7");
        AdapterState st = AdapterState.EMPTY;
        SubmitOutcome o;
        do {
            o = provider.orders().submit(ctx, req, st);
            st = o.state();
        } while (!o.settled());
        return ((SubmitOutcome.AwaitingPayment) o).ref();
    }

    @Test
    void claimsRoundTripIsIdempotentPerClaimNo() {
        var ctx = CjTestContexts.ctx(stub);
        SupplierOrderRef ref = order();
        var claims = provider.claims().orElseThrow();
        var options = claims.claimOptions(ctx, ref, List.of(new ClaimLine("1", "V-7", 1)));
        assertThat(options.types()).containsExactlyInAnyOrder(ClaimType.REFUND, ClaimType.RESHIP);
        assertThat(options.reasonCodes()).containsExactly("1");
        assertThat(options.attributes()).containsEntry("maxRefund", "9.00");

        var req = new ClaimRequest(
                "AS-" + UUID.randomUUID().toString().substring(0, 6),
                ref,
                ClaimType.REFUND,
                List.of(new ClaimLine("1", "V-7", 1)),
                "1",
                "box crushed",
                List.of(URI.create("https://files.example.test/e1.jpg")));
        var created = claims.createClaim(ctx, req);
        assertThat(created.status()).isEqualTo(ClaimStatus.SUBMITTED);
        assertThat(stub.disputes.get(created.ref().claimId()).get("images").asInt())
                .isEqualTo(1);
        assertThat(claims.createClaim(ctx, req).ref().claimId())
                .as("same claimNo")
                .isEqualTo(created.ref().claimId());
        assertThat(claims.getClaim(ctx, created.ref()).status()).isEqualTo(ClaimStatus.PROCESSING);
        claims.reply(ctx, created.ref(), "photos attached", List.of(URI.create("https://files.example.test/e2.jpg")));
        claims.cancelClaim(ctx, created.ref());
        assertThat(catchThrowableOfType(
                                SpiException.class,
                                () -> claims.createClaim(
                                        ctx,
                                        new ClaimRequest(
                                                "AS-R", ref, ClaimType.RETURN, req.lines(), "1", "", List.of())))
                        .kind())
                .isEqualTo(SpiException.Kind.UNSUPPORTED);
    }

    @Test
    void trackingFollowsAReplacedNumber() {
        stub.replacedTracking.put("OLD-1", "NEW-1");
        var view = provider.tracking().orElseThrow().track(CjTestContexts.ctx(stub), order(), "OLD-1");
        assertThat(view.trackingNo()).isEqualTo("NEW-1");
        assertThat(view.status()).isEqualTo(TrackingStatus.DELIVERED);
        assertThat(view.carrierName()).isEqualTo("USPS");
        assertThat(view.deliveredAt()).isNotNull();
        assertThat(CjTrackingPort.status("In transit")).isEqualTo(TrackingStatus.IN_TRANSIT);
        assertThat(CjTrackingPort.status("Returned to sender")).isEqualTo(TrackingStatus.RETURNED);
        assertThat(CjTrackingPort.status("??")).isEqualTo(TrackingStatus.UNKNOWN);
    }

    @Test
    void categoriesAreFlattenedWithParents() {
        var cats = provider.catalog().orElseThrow().categories(CjTestContexts.ctx(stub));
        assertThat(cats)
                .extracting(c -> c.categoryId() + "<" + c.parentId())
                .containsExactly("C-1<", "C-2<C-1", "C-3<C-2");
    }

    @Test
    void quotesParseAgingAndAreCachedForSixHours() {
        var ctx = CjTestContexts.ctx(stub);
        var req = new QuoteRequest(
                "", "US", "CA", "91761", CjTestContexts.po("PO-Q", "V-8").lines());
        stub.server.clear();
        var quotes = provider.quotes().orElseThrow().quoteShipping(ctx, req);
        provider.quotes().orElseThrow().quoteShipping(ctx, req);
        assertThat(stub.count("freightCalculate")).isEqualTo(1);
        assertThat(quotes)
                .filteredOn(q -> q.optionCode().equals("USPS+"))
                .singleElement()
                .satisfies(q -> {
                    assertThat(q.minDays()).isEqualTo(2);
                    assertThat(q.maxDays()).isEqualTo(5);
                });
        assertThat(CjQuotePort.aging("7")).containsExactly(7, 7);
        assertThat(CjQuotePort.aging(null)).containsExactly(0, 30);
    }

    @Test
    void registerSendsOneRequestPlusAWalletRequest() {
        stub.webhookSets.clear();
        provider.webhooks()
                .orElseThrow()
                .register(
                        CjTestContexts.ctx(stub),
                        URI.create("https://hooks.example.test/webhooks/supply/cj/cj-main"),
                        EnumSet.allOf(EventTopic.class));
        assertThat(stub.webhookSets).hasSize(2);
        assertThat(stub.webhookSets.get(0))
                .contains("\"product\"", "\"stock\"", "\"order\"", "\"logistics\"", "\"dispute\"")
                .doesNotContain("\"wallet\"");
        assertThat(stub.webhookSets.get(1)).contains("\"wallet\"", "ENABLE");
    }

    @Test
    void lookupOnlyAcceptsAnExactOrderNumber() {
        var ctx = CjTestContexts.ctx(stub);
        assertThat(provider.orders().findByExternalRef(ctx, "PO-NEVER")).isEmpty();
        SupplierOrderRef ref = order();
        assertThat(provider.orders().findByExternalRef(ctx, ref.purchaseOrderNo()))
                .hasValueSatisfying(v -> assertThat(v.ref().supplierOrderId()).isEqualTo(ref.supplierOrderId()));
        assertThat(provider.orders().getBatch(ctx, List.of(ref)))
                .singleElement()
                .satisfies(v -> assertThat(v.ref().purchaseOrderNo()).isEqualTo(ref.purchaseOrderNo()));
        assertThat(provider.payment().orElseThrow().balance(ctx).available().isPositive())
                .isTrue();
    }
}
