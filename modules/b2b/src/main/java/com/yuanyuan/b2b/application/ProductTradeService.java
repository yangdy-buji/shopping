package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ProductTradeAdminApi;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository.TradeRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/** 产品内部贸易信息（b2b-#44）。权限 b2b:cost 由 web-admin 判；这里只做数据与校验。 */
@Service
class ProductTradeService implements ProductTradeAdminApi {

    static final int MAX_INCOTERM = 8;
    static final int MAX_SOURCE_REF = 255;
    static final int MAX_SOURCE_KEY = 64;
    private static final TypeReference<LinkedHashMap<String, String>> RAW = new TypeReference<>() {};

    private final ProductTradeRepository repo;
    private final ListingRepository listings;
    private final CatalogAdminApi catalog;
    private final Clock clock;

    ProductTradeService(ProductTradeRepository repo, ListingRepository listings, CatalogAdminApi catalog, Clock clock) {
        this.repo = repo;
        this.listings = listings;
        this.catalog = catalog;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProductTradeView> ofListing(long listingId) {
        listings.find(listingId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        List<Long> ids = listings.productIds(listingId);
        Map<Long, TradeRow> rows =
                repo.find(ids).stream().collect(Collectors.toMap(TradeRow::productId, Function.identity()));
        List<ProductTradeView> out = new ArrayList<>();
        for (Long id : ids) {
            CatalogAdminApi.ProductAdminView p = catalog.getProduct(id);
            TradeRow t = rows.get(id);
            out.add(new ProductTradeView(
                    id,
                    p.title(),
                    p.gtin(),
                    t == null ? null : t.floorPrice(),
                    t == null ? null : t.currency(),
                    t == null ? null : t.incoterm(),
                    t == null ? null : t.moqQty(),
                    t == null ? null : t.sourceRef(),
                    t == null || t.rawJson() == null ? Map.of() : B2bJson.JSON.readValue(t.rawJson(), RAW),
                    t == null ? null : t.version(),
                    t == null ? null : t.updatedAt().toInstant(ZoneOffset.UTC)));
        }
        return out;
    }

    @Override
    @Transactional
    public void save(SaveProductTradeCommand cmd) {
        String currency = blank(cmd.currency()) ? null : cmd.currency().strip().toUpperCase(java.util.Locale.ROOT);
        String incoterm = blank(cmd.incoterm()) ? null : cmd.incoterm().strip().toUpperCase(java.util.Locale.ROOT);
        validate(cmd.floorPrice(), currency, incoterm, cmd.moqQty());
        if (listings.listingIdsOfProductLocking(cmd.productId()).isEmpty()) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
        if (cmd.version() == null) {
            try {
                repo.insert(cmd.productId(), cmd.floorPrice(), currency, incoterm, cmd.moqQty(), cmd.operatorId(), now);
            } catch (DuplicateKeyException e) {
                throw new BizException(B2bError.B2B_CONFLICT);
            }
        } else if (repo.update(
                        cmd.productId(),
                        cmd.version(),
                        cmd.floorPrice(),
                        currency,
                        incoterm,
                        cmd.moqQty(),
                        cmd.operatorId(),
                        now)
                == 0) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    /** 导入写一整条（调用方在自己的事务里）；sourceKey 已被别的产品占用 B2B_CONFLICT。 */
    void importTrade(long productId, ImportedTrade t, long operatorId) {
        String currency = blank(t.currency()) ? null : t.currency().strip().toUpperCase(java.util.Locale.ROOT);
        String incoterm = blank(t.incoterm()) ? null : t.incoterm().strip().toUpperCase(java.util.Locale.ROOT);
        validate(t.floorPrice(), currency, incoterm, t.moqQty());
        if (blank(t.sourceKey())
                || t.sourceKey().length() > MAX_SOURCE_KEY
                || (t.sourceRef() != null && t.sourceRef().length() > MAX_SOURCE_REF)) {
            throw invalid();
        }
        repo.findBySourceKey(t.sourceKey()).ifPresent(r -> {
            if (r.productId() != productId) {
                throw new BizException(B2bError.B2B_CONFLICT);
            }
        });
        repo.upsertImported(
                productId,
                t.sourceKey(),
                t.floorPrice(),
                currency,
                incoterm,
                t.moqQty(),
                t.sourceRef(),
                t.raw() == null ? null : B2bJson.JSON.writeValueAsString(new LinkedHashMap<>(t.raw())),
                operatorId,
                LocalDateTime.now(clock.withZone(ZoneOffset.UTC)));
    }

    private static void validate(BigDecimal price, String currency, String incoterm, Integer moq) {
        boolean priceOk = price == null
                ? currency == null
                : currency != null
                        && price.signum() >= 0
                        && price.scale() <= 2
                        && price.precision() - price.scale() <= 16;
        if (!priceOk
                || (currency != null && !validCurrency(currency))
                || (incoterm != null && (incoterm.length() > MAX_INCOTERM || !incoterm.matches("[A-Z]{3}")))
                || (moq != null && moq < 1)) {
            throw invalid();
        }
    }

    private static boolean validCurrency(String c) {
        try {
            return c.matches("[A-Z]{3}") && Currency.getInstance(c).getDefaultFractionDigits() == 2;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static BizException invalid() {
        return new BizException(CommonError.COMMON_INVALID_ARGUMENT);
    }
}
