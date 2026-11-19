package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.CatalogPort;
import com.yuanyuan.spi.supply.InventoryPort;
import com.yuanyuan.spi.supply.QuotePort;
import com.yuanyuan.spi.supply.QuoteRequest;
import com.yuanyuan.spi.supply.ShippingQuote;
import com.yuanyuan.spi.supply.SourceProduct;
import com.yuanyuan.spi.supply.SourceVariant;
import com.yuanyuan.spi.supply.StockLevel;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.supply.api.SourceQuoteApi;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 货源只读试算（平台 SPI X2，待定 X2-1）：经首个启用连接调接入包、错误换成 SUP_ 码、库存按变体合计、运费按价排序。 */
class SourceQuoteServiceTest {

    SupplierRepository repo = mock(SupplierRepository.class);
    SupplierCalls calls = mock(SupplierCalls.class);
    SupplierProvider provider = mock(SupplierProvider.class);
    CatalogPort catalog = mock(CatalogPort.class);
    InventoryPort inventory = mock(InventoryPort.class);
    QuotePort quotes = mock(QuotePort.class);
    SourceQuoteService service = new SourceQuoteService(repo, calls);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void wire() {
        when(repo.findSupplier(7L))
                .thenReturn(Optional.of(new SupplierRow(
                        7, "cj", "CJ", "cj", "DROPSHIP", "PREPAID", "US", null, 3, null, "ACTIVE", 0, Instant.EPOCH)));
        when(repo.firstActiveConnection(7L))
                .thenReturn(Optional.of(new ConnectionRow(
                        1, 7, "cj-main", "SANDBOX", null, null, null, null, null, "ACTIVE", "UP", null, null, null,
                        0)));
        when(calls.call(eq("cj"), eq("cj-main"), isNull(), any()))
                .thenAnswer(inv ->
                        ((BiFunction<SupplierProvider, CallContext, Object>) inv.getArgument(3)).apply(provider, null));
        when(provider.catalog()).thenReturn(Optional.of(catalog));
        when(provider.inventory()).thenReturn(Optional.of(inventory));
        when(provider.quotes()).thenReturn(Optional.of(quotes));
    }

    @Test
    void productDetailCarriesVariantsDimsAndImages() {
        when(catalog.getProduct(any(), eq("P1")))
                .thenReturn(Optional.of(new SourceProduct(
                        "P1",
                        "Neck Fan",
                        "",
                        "C9",
                        List.of(URI.create("https://img.example.com/1.jpg")),
                        List.of(new SourceVariant(
                                "V1",
                                "P1",
                                "SKU1",
                                Map.of("color", "white"),
                                Money.usd("4.20"),
                                300,
                                Map.of("dimsMm", "200x100x50"))),
                        Map.of())));
        SourceQuoteApi.SourceProductDetail d = service.product(7, "P1");
        assertThat(d.title()).isEqualTo("Neck Fan");
        assertThat(d.images()).hasSize(1);
        assertThat(d.variants()).singleElement().satisfies(v -> {
            assertThat(v.cost()).isEqualTo(Money.usd("4.20"));
            assertThat(v.weightGrams()).isEqualTo(300);
            assertThat(v.dimsMm()).isEqualTo("200x100x50");
        });
    }

    @Test
    void missingProductAndCatalogErrorsMapToSupplyCodes() {
        when(catalog.getProduct(any(), eq("GONE"))).thenReturn(Optional.empty());
        assertThat(code(() -> service.product(7, "GONE"))).isEqualTo("SUP_SOURCE_PRODUCT_NOT_FOUND");
        when(catalog.getProduct(any(), eq("SLOW"))).thenThrow(SpiException.retryable("timeout"));
        assertThat(code(() -> service.product(7, "SLOW"))).isEqualTo("SUP_CATALOG_UNAVAILABLE");
        when(provider.catalog()).thenReturn(Optional.empty());
        assertThat(code(() -> service.product(7, "P1"))).isEqualTo("SUP_CATALOG_UNSUPPORTED");
        assertThat(code(() -> service.product(99, "P1"))).isEqualTo("SUP_SUPPLIER_NOT_FOUND");
    }

    @Test
    void stockIsSummedPerVariant() {
        when(inventory.queryStock(any(), eq(List.of("V1", "V2"))))
                .thenReturn(List.of(
                        new StockLevel("V1", "US-CA", 30, Instant.EPOCH),
                        new StockLevel("V1", "US-NJ", 25, Instant.EPOCH),
                        new StockLevel("V2", "", 4, Instant.EPOCH)));
        assertThat(service.stock(7, List.of("V1", "V2")))
                .containsExactly(new SourceQuoteApi.VariantStock("V1", 55), new SourceQuoteApi.VariantStock("V2", 4));
        when(provider.inventory()).thenReturn(Optional.empty());
        assertThat(code(() -> service.stock(7, List.of("V1")))).isEqualTo("SUP_STOCK_UNSUPPORTED");
    }

    @Test
    void quoteSendsOnlyDestinationAndSortsByCost() {
        ArgumentCaptor<QuoteRequest> req = ArgumentCaptor.forClass(QuoteRequest.class);
        when(quotes.quoteShipping(any(), req.capture()))
                .thenReturn(List.of(
                        new ShippingQuote("EXP", "Express", Money.usd("6.00"), 2, 4, Map.of()),
                        new ShippingQuote("STD", "Standard", Money.usd("2.50"), 5, 8, Map.of())));
        List<SourceQuoteApi.QuoteOption> out =
                service.quote(7, "V1", new SourceQuoteApi.QuoteDestination("US", "CA", "90001"));
        assertThat(out).extracting(SourceQuoteApi.QuoteOption::optionCode).containsExactly("STD", "EXP");
        assertThat(req.getValue().destState()).isEqualTo("CA");
        assertThat(req.getValue().shipFromCountry()).isEqualTo("US");
        assertThat(req.getValue().lines()).singleElement().satisfies(l -> {
            assertThat(l.sourceVariantId()).isEqualTo("V1");
            assertThat(l.quantity()).isEqualTo(1);
        });
        when(quotes.quoteShipping(any(), any())).thenThrow(SpiException.quotaExhausted("points"));
        assertThat(code(() -> service.quote(7, "V1", new SourceQuoteApi.QuoteDestination("US", "CA", "90001"))))
                .isEqualTo("SUP_QUOTE_UNAVAILABLE");
        when(provider.quotes()).thenReturn(Optional.empty());
        assertThat(code(() -> service.quote(7, "V1", new SourceQuoteApi.QuoteDestination("US", "CA", "90001"))))
                .isEqualTo("SUP_QUOTE_UNSUPPORTED");
        assertThat(code(() -> service.quote(7, "V1", new SourceQuoteApi.QuoteDestination("", "CA", null))))
                .isEqualTo("SUP_INVALID_ARGUMENT");
    }

    static String code(Runnable r) {
        BizException e = catchThrowableOfType(BizException.class, r::run);
        assertThat(e).as("expected BizException").isNotNull();
        return e.code();
    }
}
