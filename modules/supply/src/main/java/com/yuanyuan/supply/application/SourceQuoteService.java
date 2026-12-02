package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.QuoteRequest;
import com.yuanyuan.spi.supply.ShippingQuote;
import com.yuanyuan.spi.supply.SourceProduct;
import com.yuanyuan.spi.supply.SourceVariant;
import com.yuanyuan.spi.supply.StockLevel;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.supply.api.SourceQuoteApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.springframework.stereotype.Service;

/**
 * {@link SourceQuoteApi} 的实现（平台 SPI 计划 X2，待定 X2-1）：只读，经 {@link SupplierCalls} 按供应商的首个启用连接调接入包，不写任何表、不开事务。
 * 运费试算用一件该变体、预期单价取变体成本（详情拿不到时 0.01，只为满足契约的必填项）。
 */
@Service
class SourceQuoteService implements SourceQuoteApi {

    private final SupplierRepository suppliers;
    private final SupplierCalls calls;

    SourceQuoteService(SupplierRepository suppliers, SupplierCalls calls) {
        this.suppliers = suppliers;
        this.calls = calls;
    }

    @Override
    public SourceProductDetail product(long supplierId, String extProductId) {
        requireId(extProductId);
        SupplierRow s = supplier(supplierId);
        Optional<SourceProduct> found;
        try {
            found = call(
                    s,
                    (p, ctx) -> p.catalog()
                            .orElseThrow(() -> SpiException.unsupported("catalog"))
                            .getProduct(ctx, extProductId));
        } catch (SpiException e) {
            throw e.kind() == SpiException.Kind.UNSUPPORTED
                    ? new BizException(SupplyError.SUP_CATALOG_UNSUPPORTED)
                    : new BizException(SupplyError.SUP_CATALOG_UNAVAILABLE);
        }
        SourceProduct p = found.orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        return new SourceProductDetail(
                supplierId,
                p.sourceProductId(),
                p.title(),
                p.categoryId(),
                p.images(),
                p.variants().stream().map(SourceQuoteService::variant).toList());
    }

    @Override
    public List<VariantStock> stock(long supplierId, List<String> extVariantIds) {
        if (extVariantIds == null || extVariantIds.isEmpty()) {
            return List.of();
        }
        extVariantIds.forEach(SourceQuoteService::requireId);
        SupplierRow s = supplier(supplierId);
        List<StockLevel> levels;
        try {
            levels = call(
                    s,
                    (p, ctx) -> p.inventory()
                            .orElseThrow(() -> SpiException.unsupported("inventory"))
                            .queryStock(ctx, List.copyOf(extVariantIds)));
        } catch (SpiException e) {
            throw e.kind() == SpiException.Kind.UNSUPPORTED
                    ? new BizException(SupplyError.SUP_STOCK_UNSUPPORTED)
                    : new BizException(SupplyError.SUP_QUOTE_UNAVAILABLE);
        }
        Map<String, Long> sum = new LinkedHashMap<>();
        for (StockLevel l : levels) {
            sum.merge(l.sourceVariantId(), l.available(), Long::sum);
        }
        List<VariantStock> out = new ArrayList<>();
        sum.forEach((k, v) -> out.add(new VariantStock(k, v)));
        return out;
    }

    @Override
    public List<QuoteOption> quote(long supplierId, String extVariantId, QuoteDestination destination) {
        requireId(extVariantId);
        if (destination == null
                || destination.country() == null
                || destination.country().isBlank()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        SupplierRow s = supplier(supplierId);
        QuoteRequest req = new QuoteRequest(
                s.defaultShipFrom(),
                destination.country(),
                destination.state(),
                destination.postalCode(),
                List.of(new PurchaseLine(
                        "1", extVariantId, 1, com.yuanyuan.common.Money.of("0.01", SiteContext.currency()), Map.of())));
        List<ShippingQuote> quotes;
        try {
            quotes = call(
                    s,
                    (p, ctx) -> p.quotes()
                            .orElseThrow(() -> SpiException.unsupported("quote"))
                            .quoteShipping(ctx, req));
        } catch (SpiException e) {
            throw e.kind() == SpiException.Kind.UNSUPPORTED
                    ? new BizException(SupplyError.SUP_QUOTE_UNSUPPORTED)
                    : new BizException(SupplyError.SUP_QUOTE_UNAVAILABLE);
        }
        return quotes.stream()
                .map(q -> new QuoteOption(q.optionCode(), q.name(), q.cost(), q.minDays(), q.maxDays()))
                .sorted(Comparator.comparing(QuoteOption::cost)
                        .thenComparingInt(QuoteOption::maxDays)
                        .thenComparing(QuoteOption::optionCode))
                .toList();
    }

    private <R> R call(SupplierRow s, BiFunction<SupplierProvider, CallContext, R> fn) {
        ConnectionRow conn = suppliers
                .firstActiveConnection(s.id())
                .orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
        return calls.call(s.providerCode(), conn.connectionId(), null, fn);
    }

    private SupplierRow supplier(long id) {
        return suppliers.findSupplier(id).orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
    }

    private static SourceVariantDetail variant(SourceVariant v) {
        return new SourceVariantDetail(
                v.sourceVariantId(),
                v.sku(),
                v.options(),
                v.cost(),
                v.weightGrams(),
                v.attributes().getOrDefault(VARIANT_DIMS_MM, ""));
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }
}
