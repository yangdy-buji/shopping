package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.supply.SourceProductImported;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.CatalogPage;
import com.yuanyuan.spi.supply.CatalogPort;
import com.yuanyuan.spi.supply.CatalogQuery;
import com.yuanyuan.spi.supply.SourceProduct;
import com.yuanyuan.spi.supply.SourceVariant;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.domain.CurationChecks;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.ProductRow;
import com.yuanyuan.supply.infrastructure.CatalogRepository.VariantRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@link SourceCatalogApi} 的实现（登记、查看、选品审核）。 */
@Service
class SourceCatalogService implements SourceCatalogApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 目录搜索结果缓存时长（CJ 一次搜索耗 50 分，供应链页「选品入库」）。 */
    static final Duration SEARCH_TTL = Duration.ofHours(24);

    static final int SEARCH_CACHE_MAX = 500;

    private record Cached(CatalogPage page, Instant at) {}

    private final Map<String, Cached> searchCache = new ConcurrentHashMap<>();

    private final CatalogRepository catalog;
    private final SupplierRepository suppliers;
    private final SupplierCalls calls;
    private final SupplySettings settings;
    private final IdGenerator ids;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    SourceCatalogService(
            CatalogRepository catalog,
            SupplierRepository suppliers,
            SupplierCalls calls,
            SupplySettings settings,
            IdGenerator ids,
            Clock clock,
            ApplicationEventPublisher events,
            PlatformTransactionManager txManager) {
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.calls = calls;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
    }

    // ---------------------------------------------------------------- 目录搜索与拉取

    @Override
    public SearchResult search(SearchCommand cmd) {
        if (cmd.page() < 1 || cmd.pageSize() < 1 || cmd.pageSize() > 100) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        SupplierRow s = supplier(cmd.supplierId());
        ConnectionRow conn = connection(s);
        String key =
                s.id() + "|" + nz(cmd.keyword()) + "|" + nz(cmd.categoryId()) + "|" + cmd.page() + "|" + cmd.pageSize();
        Instant now = clock.instant();
        Cached hit = searchCache.get(key);
        boolean cached = hit != null && hit.at().plus(SEARCH_TTL).isAfter(now);
        CatalogPage page;
        if (cached) {
            page = hit.page();
        } else {
            CatalogQuery q = new CatalogQuery(cmd.keyword(), cmd.categoryId(), cmd.page(), cmd.pageSize());
            page = catalogCall(s, conn, (port, ctx) -> port.search(ctx, q));
            if (searchCache.size() >= SEARCH_CACHE_MAX) {
                searchCache
                        .entrySet()
                        .removeIf(e -> e.getValue().at().plus(SEARCH_TTL).isBefore(now));
                if (searchCache.size() >= SEARCH_CACHE_MAX) {
                    searchCache.clear();
                }
            }
            searchCache.put(key, new Cached(page, now));
        }
        List<SearchItem> items = page.items().stream()
                .map(p -> new SearchItem(
                        p.sourceProductId(),
                        p.title(),
                        p.categoryId(),
                        p.variants().stream()
                                .map(SourceVariant::cost)
                                .min(Money::compareTo)
                                .orElse(null),
                        p.variants().size(),
                        catalog.productExists(s.id(), p.sourceProductId())))
                .toList();
        return new SearchResult(items, page.page(), page.hasMore(), cached);
    }

    /** 目录变体属性里的尺寸（毫米，{@code 长x宽x高}）与 HS 编码：契约 {@code SourceVariant} 没有专门字段，接入包放在 attributes（S5，platform-spi #363）。 */
    public static final String VARIANT_DIMS_MM = "dimsMm";

    public static final String VARIANT_HS_CODE = "hsCode";

    @Override
    public SourceProductView importFromCatalog(long supplierId, String extProductId, long operatorId) {
        if (blank(extProductId, 64)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        SupplierRow s = supplier(supplierId);
        ConnectionRow conn = connection(s);
        Optional<SourceProduct> found = catalogCall(s, conn, (port, ctx) -> port.getProduct(ctx, extProductId));
        SourceProduct p = found.orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        // 目录调用在事务外；登记经事务模板（自调用不经代理，G1 的 SourceProductImported 须在事务里发布才会登记投递）
        ImportSourceProductCommand cmd = new ImportSourceProductCommand(
                supplierId,
                p.sourceProductId(),
                p.title(),
                p.categoryId(),
                p.attributes(),
                p.variants().stream()
                        .map(v -> new VariantInput(
                                v.sourceVariantId(),
                                v.sku(),
                                v.options(),
                                v.weightGrams() > 0 ? v.weightGrams() : null,
                                v.attributes().get(VARIANT_DIMS_MM),
                                v.attributes().get(VARIANT_HS_CODE),
                                v.cost()))
                        .toList(),
                operatorId,
                p.images().stream().map(java.net.URI::toString).toList());
        return tx.execute(st -> importProduct(cmd));
    }

    /** 经目录端口调用；没有目录端口为 SUP_CATALOG_UNSUPPORTED，其他失败（限流、额度、超时、熔断）为 SUP_CATALOG_UNAVAILABLE。 */
    private <R> R catalogCall(
            SupplierRow s,
            ConnectionRow conn,
            java.util.function.BiFunction<CatalogPort, com.yuanyuan.spi.CallContext, R> fn) {
        try {
            return calls.call(
                    s.providerCode(),
                    conn.connectionId(),
                    null,
                    (p, ctx) -> fn.apply(p.catalog().orElseThrow(() -> SpiException.unsupported("catalog")), ctx));
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.UNSUPPORTED) {
                throw new BizException(SupplyError.SUP_CATALOG_UNSUPPORTED);
            }
            throw new BizException(SupplyError.SUP_CATALOG_UNAVAILABLE);
        }
    }

    private SupplierRow supplier(long id) {
        return suppliers.findSupplier(id).orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
    }

    private ConnectionRow connection(SupplierRow s) {
        return suppliers
                .firstActiveConnection(s.id())
                .orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * 导入供应商商品与变体（一个事务）：外部商品号、标题、变体号为空或超长，或变体成本为空、为负，抛 SUP_INVALID_ARGUMENT；供应商不存在抛 SUP_SUPPLIER_NOT_FOUND。
     * 商品按 (supplierId, extProductId) 已有的更新内容，否则新建（ACTIVE、选品状态 CANDIDATE）；变体按 extVariantId 同样新建或更新属性。
     * 新变体记一条 IMPORT 成本历史；已有变体成本变了且条件更新成功才改成本并记成本历史（带变动比例）。
     * 带图片 URL 时发 SourceProductImported 事件。
     */
    @Override
    @Transactional
    public SourceProductView importProduct(ImportSourceProductCommand cmd) {
        validateImport(cmd);
        suppliers
                .findSupplier(cmd.supplierId())
                .orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
        Instant now = clock.instant();
        long productId = upsertProduct(cmd, now);
        for (VariantInput v : cmd.variants()) {
            importVariant(cmd, productId, v, now);
        }
        publishImported(cmd, productId, now);
        return getProduct(productId);
    }

    /** 校验导入命令：外部商品号、标题、变体号为空或超长，或变体成本为空、为负，抛 SUP_INVALID_ARGUMENT。 */
    private static void validateImport(ImportSourceProductCommand cmd) {
        if (blank(cmd.extProductId(), 64)
                || blank(cmd.title(), 255)
                || cmd.variants() == null
                || cmd.variants().isEmpty()
                || cmd.variants().stream()
                        .anyMatch(v -> blank(v.extVariantId(), 64)
                                || v.cost() == null
                                || v.cost().isNegative())) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    /** 按 (supplierId, extProductId) 更新已有商品的内容，没有则新建（ACTIVE、选品状态 CANDIDATE），返回商品 id。 */
    private long upsertProduct(ImportSourceProductCommand cmd, Instant now) {
        String attrs = json(cmd.attributes());
        Optional<ProductRow> existing = catalog.findProduct(cmd.supplierId(), cmd.extProductId());
        long productId;
        if (existing.isPresent()) {
            productId = existing.get().id();
            catalog.updateProductContent(productId, cmd.title(), cmd.extCategoryId(), attrs, cmd.operatorId(), now);
        } else {
            productId = ids.nextId();
            catalog.insertProduct(
                    new ProductRow(
                            productId,
                            cmd.supplierId(),
                            cmd.extProductId(),
                            cmd.title(),
                            cmd.extCategoryId(),
                            "ACTIVE",
                            attrs,
                            CANDIDATE,
                            null,
                            now,
                            0),
                    cmd.operatorId(),
                    now);
        }
        return productId;
    }

    /** 导入一个变体：新变体插入并记 IMPORT 成本历史；已有变体更新属性，成本变了且条件更新成功才改成本并记成本历史。 */
    private void importVariant(ImportSourceProductCommand cmd, long productId, VariantInput v, Instant now) {
        Optional<VariantRow> cur = catalog.findVariant(cmd.supplierId(), v.extVariantId());
        VariantRow row = new VariantRow(
                cur.map(VariantRow::id).orElseGet(ids::nextId),
                cmd.supplierId(),
                productId,
                v.extVariantId(),
                v.extSku(),
                json(v.options()),
                v.weightG(),
                v.dimsMm(),
                v.hsCode(),
                v.cost().amount(),
                v.cost().currency().getCurrencyCode(),
                "ACTIVE",
                now,
                0);
        if (cur.isEmpty()) {
            catalog.insertVariant(row, now);
            catalog.insertCostHistory(
                    ids.nextId(),
                    cmd.supplierId(),
                    row.id(),
                    null,
                    row.costAmount(),
                    row.costCurrency(),
                    null,
                    "IMPORT",
                    null,
                    now,
                    now);
        } else {
            updateVariant(cmd, row, cur.get(), now);
        }
    }

    /** 已有变体：更新属性；成本变了且条件更新成功才改成本并记带变动比例的成本历史。 */
    private void updateVariant(ImportSourceProductCommand cmd, VariantRow row, VariantRow current, Instant now) {
        catalog.updateVariantAttributes(row, now);
        BigDecimal old = current.costAmount();
        if (old.compareTo(row.costAmount()) != 0
                && catalog.updateVariantCost(row.id(), row.costAmount(), row.costCurrency(), now, now)) {
            catalog.insertCostHistory(
                    ids.nextId(),
                    cmd.supplierId(),
                    row.id(),
                    old,
                    row.costAmount(),
                    row.costCurrency(),
                    ratio(old, row.costAmount()),
                    "IMPORT",
                    null,
                    now,
                    now);
        }
    }

    /** 带图片 URL 时发 SourceProductImported（与导入同一事务）。 */
    private void publishImported(ImportSourceProductCommand cmd, long productId, Instant now) {
        if (!cmd.imageUrls().isEmpty()) {
            events.publishEvent(new SourceProductImported(
                    DomainEvent.newEventId(),
                    cmd.extProductId(),
                    now,
                    cmd.supplierId(),
                    productId,
                    cmd.extProductId(),
                    cmd.imageUrls(),
                    SupplySettings.dropshipIdentity()));
        }
    }

    @Override
    public SourceProductView getProduct(long sourceProductId) {
        ProductRow p = catalog.findProduct(sourceProductId)
                .orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        return view(p, catalog.variantsOf(p.id()));
    }

    @Override
    public List<SourceProductView> listProducts(Long supplierId, String curationStatus, int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return catalog.listProducts(supplierId, curationStatus, n).stream()
                .map(p -> view(p, catalog.variantsOf(p.id())))
                .toList();
    }

    @Override
    @Transactional
    public void approve(long sourceProductId, long operatorId) {
        curate(sourceProductId, APPROVED, null, operatorId);
    }

    @Override
    @Transactional
    public void reject(long sourceProductId, String note, long operatorId) {
        curate(sourceProductId, REJECTED, note, operatorId);
    }

    @Override
    public CurationReport checks(long sourceProductId) {
        ProductRow p = catalog.findProduct(sourceProductId)
                .orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        SupplierRow s = supplier(p.supplierId());
        List<CurationChecks.Variant> variants = catalog.variantsOf(p.id()).stream()
                .filter(v -> "ACTIVE".equals(v.status()))
                .map(v -> new CurationChecks.Variant(
                        v.extVariantId(),
                        v.weightG(),
                        v.dimsMm(),
                        v.costAmount(),
                        catalog.hasStock(v.id()) ? catalog.totalAvailable(v.id()) : null))
                .toList();
        List<CurationChecks.Check> checks = CurationChecks.run(new CurationChecks.Input(
                p.title(),
                catalog.categoryBlocked(p.supplierId(), p.extCategoryId()).orElse(null),
                attributes(p.attributesJson()),
                variants,
                s.slaDays(),
                settings.curationMaxSlaDays(),
                settings.curationMinStock()));
        return new CurationReport(
                p.id(),
                CurationChecks.overall(checks),
                checks.stream()
                        .map(c -> new CurationCheck(c.code(), c.result(), c.detail()))
                        .toList());
    }

    @Override
    @Transactional
    public void markListed(long sourceProductId, long operatorId) {
        catalog.findProduct(sourceProductId)
                .orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        if (catalog.updateCuration(sourceProductId, APPROVED, LISTED, null, operatorId, clock.instant()) == 0) {
            throw new BizException(SupplyError.SUP_CURATION_STATUS);
        }
    }

    private static Map<String, String> attributes(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> out = new java.util.LinkedHashMap<>();
            JSON.readTree(json)
                    .properties()
                    .forEach(e -> out.put(e.getKey(), e.getValue().asString("")));
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private void curate(long id, String to, String note, long operatorId) {
        catalog.findProduct(id).orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        if (catalog.updateCuration(id, CANDIDATE, to, note, operatorId, clock.instant()) == 0) {
            throw new BizException(SupplyError.SUP_CURATION_STATUS);
        }
    }

    /** (新 - 旧) / 旧，四位小数；旧为 0 时为空。 */
    static BigDecimal ratio(BigDecimal oldAmount, BigDecimal newAmount) {
        if (oldAmount == null || oldAmount.signum() == 0) {
            return null;
        }
        return newAmount.subtract(oldAmount).divide(oldAmount, 4, RoundingMode.HALF_UP);
    }

    @SuppressWarnings("unchecked")
    private static SourceProductView view(ProductRow p, List<VariantRow> variants) {
        return new SourceProductView(
                p.id(),
                p.supplierId(),
                p.extProductId(),
                p.title(),
                p.extCategoryId(),
                p.status(),
                p.curationStatus(),
                p.curationNote(),
                p.lastSyncedAt(),
                variants.stream()
                        .map(v -> new SourceVariantView(
                                v.id(),
                                v.extVariantId(),
                                v.extSku(),
                                v.optionsJson() == null
                                        ? Map.of()
                                        : (Map<String, String>) JSON.readValue(v.optionsJson(), Map.class),
                                v.weightG(),
                                v.dimsMm(),
                                v.hsCode(),
                                Money.of(v.costAmount(), Currency.getInstance(v.costCurrency())),
                                v.status()))
                        .toList());
    }

    private static String json(Map<String, String> m) {
        return m == null || m.isEmpty() ? null : JSON.writeValueAsString(m);
    }

    private static boolean blank(String s, int max) {
        return s == null || s.isBlank() || s.length() > max;
    }
}
