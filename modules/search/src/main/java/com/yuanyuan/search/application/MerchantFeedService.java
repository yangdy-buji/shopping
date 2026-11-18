package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceQuery;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.PriceQueryApi.OfferQty;
import com.yuanyuan.search.application.MerchantFeedRules.Decision;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForFeed;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.MerchantFeedXml;
import com.yuanyuan.search.domain.MerchantFeedXml.Item;
import com.yuanyuan.search.infrastructure.MerchantFeedItemMapper;
import com.yuanyuan.search.infrastructure.MerchantFeedItemRow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * Google Merchant Center 商品 feed（平台 SPI 计划 K4，复用 sitemap 链路，见 {@link SitemapService}）：
 * merchant_feed_item 按 offer 由事件增量维护，worker 定期逐条回查商品、价格、库存后生成 {@code feeds/google-merchant.xml}
 * 写入对象存储，买家站 {@code /feeds/google-merchant.xml} 经后端白名单读取。
 *
 * <p>表的作用：记住曾经进过 feed 的 offer。商品读接口只返回在售 offer，下架的 offer 靠这张表在下一次生成时标 out_of_stock
 * （评审页 A7），离线超过 30 天才移除；被排除的 offer 记原因供排查。开关 {@code search.merchant-feed} 关闭时不维护、不生成、出口 404。
 */
@Service
public class MerchantFeedService {

    private static final Logger log = LoggerFactory.getLogger(MerchantFeedService.class);
    public static final String FLAG = "search.merchant-feed";
    public static final String FILE_NAME = "google-merchant.xml";
    static final String STORE_BRAND_KEY = "search.merchant-feed.store-brand";
    static final String UTM_CAMPAIGN_KEY = "search.merchant-feed.utm-campaign";
    static final String DEFAULT_STORE_BRAND = "vsmall";
    static final String DEFAULT_UTM_CAMPAIGN = "gmc_free_listings";
    static final Duration OFFLINE_KEEP = Duration.ofDays(30);
    private static final String KEY = "feeds/" + FILE_NAME;
    private static final String CONTENT_TYPE = "application/xml";
    private static final long MAX_FILE_BYTES = 200L * 1024 * 1024;
    private static final int BATCH = 200;

    private final MerchantFeedItemMapper items;
    private final SearchCatalogSource source;
    private final PriceQueryApi prices;
    private final StockQueryApi stocks;
    private final FeatureFlags flags;
    private final SysConfig config;
    private final ObjectProvider<ObjectStorage> storage;
    private final Clock clock;
    private final String baseUrl;
    private Integer writtenHash;

    MerchantFeedService(
            MerchantFeedItemMapper items,
            SearchCatalogSource source,
            PriceQueryApi prices,
            StockQueryApi stocks,
            FeatureFlags flags,
            SysConfig config,
            ObjectProvider<ObjectStorage> storage,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl) {
        this.items = items;
        this.source = source;
        this.prices = prices;
        this.stocks = stocks;
        this.flags = flags;
        this.config = config;
        this.storage = storage;
        this.clock = clock;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    public boolean enabled() {
        return flags.isOn(FLAG);
    }

    // ---------- 增量维护 ----------

    /** 产品内容变更：该产品已在表里的 offer 与当前在售的 offer 一起重算。 */
    public void onProduct(long productId) {
        if (!enabled()) {
            return;
        }
        Set<Long> ids = new LinkedHashSet<>();
        items.selectList(new QueryWrapper<MerchantFeedItemRow>()
                        .eq("product_id", productId)
                        .select("offer_id"))
                .forEach(r -> ids.add(r.offerId));
        for (ProductForIndex p : source.getProductsForIndex(List.of(productId))) {
            p.offers().stream().map(OfferForIndex::offerId).forEach(ids::add);
        }
        refresh(ids);
    }

    /** offer 上下架、改价、库存变化。 */
    public void onOffer(long offerId) {
        if (enabled()) {
            refresh(List.of(offerId));
        }
    }

    /**
     * 回查并更新这些 offer 的条目，返回应进文件的条目。下架且表里没有的 offer 不新增（从未进过 feed）；离线超过 30 天的删除。
     */
    List<Item> refresh(Collection<Long> offerIds) {
        List<Long> ids = offerIds.stream().distinct().toList();
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += BATCH) {
            out.addAll(refreshBatch(ids.subList(i, Math.min(i + BATCH, ids.size()))));
        }
        return out;
    }

    private List<Item> refreshBatch(List<Long> ids) {
        Map<Long, OfferForFeed> feed = new HashMap<>();
        source.offersForFeed(ids).forEach(o -> feed.put(o.offerId(), o));
        Map<Long, EffectivePriceView> price = new HashMap<>();
        if (!feed.isEmpty()) {
            List<OfferQty> q = feed.keySet().stream()
                    .map(id -> new OfferQty(id, Quantity.of(1)))
                    .toList();
            prices.getEffectivePrices(new EffectivePriceQuery(q, clock.instant(), null, "WEB", false))
                    .forEach(p -> price.put(p.offerId(), p));
        }
        Map<Long, Boolean> inStock = new HashMap<>();
        if (!feed.isEmpty()) {
            for (OfferStockView s : stocks.batchGetStock(List.copyOf(feed.keySet()))) {
                inStock.put(s.offerId(), s.inStock());
            }
        }
        Map<Long, MerchantFeedItemRow> rows = new HashMap<>();
        items.selectByIds(ids).forEach(r -> rows.put(r.offerId, r));
        String storeBrand = config.getString(STORE_BRAND_KEY, DEFAULT_STORE_BRAND);
        String campaign = config.getString(UTM_CAMPAIGN_KEY, DEFAULT_UTM_CAMPAIGN);
        LocalDateTime now = now();
        LocalDateTime offlineCutoff = now.minus(OFFLINE_KEEP);
        List<Item> out = new ArrayList<>();
        for (Long id : ids) {
            OfferForFeed o = feed.get(id);
            MerchantFeedItemRow row = rows.get(id);
            if (o == null) {
                if (row != null) {
                    items.deleteById(id);
                }
                continue;
            }
            EffectivePriceView p = price.get(id);
            Decision d = MerchantFeedRules.decide(
                    o,
                    p == null ? null : p.unitPrice(),
                    p == null ? null : p.regularPrice(),
                    inStock.getOrDefault(id, false),
                    baseUrl,
                    storeBrand,
                    campaign);
            if (row == null && d.offline()) {
                continue;
            }
            LocalDateTime since =
                    !d.offline() ? null : row != null && row.unavailableSince != null ? row.unavailableSince : now;
            if (since != null && since.isBefore(offlineCutoff)) {
                items.deleteById(id);
                continue;
            }
            save(row, o, d, since, now);
            if (d.item() != null) {
                out.add(d.item());
            }
        }
        return out;
    }

    private void save(MerchantFeedItemRow row, OfferForFeed o, Decision d, LocalDateTime since, LocalDateTime now) {
        String availability = d.availability() == null ? null : d.availability().code;
        String hash = sha256(d.item() != null ? d.item().toString() : d.excludedReason());
        if (row == null) {
            MerchantFeedItemRow r = new MerchantFeedItemRow();
            r.offerId = o.offerId();
            r.productId = o.productId();
            r.availability = availability;
            r.excludedReason = d.excludedReason();
            r.contentHash = hash;
            r.unavailableSince = since;
            r.createdAt = now;
            r.updatedAt = now;
            try {
                items.insert(r);
                return;
            } catch (DuplicateKeyException e) {
                row = items.selectById(o.offerId());
                if (row == null) {
                    return;
                }
            }
        }
        if (hash.equals(row.contentHash)
                && java.util.Objects.equals(since, row.unavailableSince)
                && row.productId == o.productId()) {
            return;
        }
        row.productId = o.productId();
        row.availability = availability;
        row.excludedReason = d.excludedReason();
        row.contentHash = hash;
        row.unavailableSince = since;
        row.updatedAt = now;
        items.updateById(row);
    }

    // ---------- 每日校正 ----------

    /** 补漏（事件丢失、开关打开前已有的在售商品）并删除离线超过 30 天的条目；顺带清空“内容没变不重写”的记录。 */
    public synchronized void reconcile() {
        writtenHash = null;
        String cursor = null;
        do {
            CursorPage<Long> page = source.listIndexableProductIds(cursor, BATCH);
            List<Long> onShelf = new ArrayList<>();
            for (ProductForIndex p : source.getProductsForIndex(page.items())) {
                p.offers().stream().map(OfferForIndex::offerId).forEach(onShelf::add);
            }
            if (!onShelf.isEmpty()) {
                Set<Long> known = new java.util.HashSet<>();
                items.selectByIds(onShelf).forEach(r -> known.add(r.offerId));
                refresh(onShelf.stream().filter(id -> !known.contains(id)).toList());
            }
            cursor = page.nextCursor();
        } while (cursor != null);
        items.delete(new QueryWrapper<MerchantFeedItemRow>().lt("unavailable_since", now().minus(OFFLINE_KEEP)));
    }

    // ---------- 生成 ----------

    /** 开关关闭时跳过；表为空时先校正一次（首次打开开关）。每条都回查，价格、库存、上下架以生成时为准。 */
    public synchronized void generate() {
        if (!enabled()) {
            return;
        }
        ObjectStorage store = storage.getIfAvailable();
        if (store == null) {
            log.warn("merchant feed generation skipped: object storage not configured");
            return;
        }
        if (items.selectCount(new QueryWrapper<>()) == 0) {
            reconcile();
        }
        List<Item> all = new ArrayList<>();
        long after = 0;
        List<MerchantFeedItemRow> batch;
        do {
            batch = items.selectList(new QueryWrapper<MerchantFeedItemRow>()
                    .select("offer_id")
                    .gt("offer_id", after)
                    .orderByAsc("offer_id")
                    .last("LIMIT " + BATCH));
            if (!batch.isEmpty()) {
                after = batch.getLast().offerId;
                all.addAll(refresh(batch.stream().map(r -> r.offerId).toList()));
            }
        } while (batch.size() == BATCH);
        all.sort(Comparator.comparingLong(i -> Long.parseLong(i.id())));
        String brand = config.getString(STORE_BRAND_KEY, DEFAULT_STORE_BRAND);
        byte[] content = MerchantFeedXml.render(brand, baseUrl + "/", all);
        int hash = Arrays.hashCode(content);
        if (writtenHash == null || writtenHash != hash) {
            store.put(KEY, CONTENT_TYPE, content);
            writtenHash = hash;
            log.info("merchant feed written: items={}", all.size());
        }
    }

    // ---------- 读取 ----------

    /** @param name 只接受 google-merchant.xml；开关关闭时为空（出口 404），不读对象存储里的旧文件 */
    public Optional<byte[]> file(String name) {
        if (!FILE_NAME.equals(name) || !enabled()) {
            return Optional.empty();
        }
        ObjectStorage store = storage.getIfAvailable();
        if (store == null) {
            return Optional.empty();
        }
        try {
            return store.get(KEY, MAX_FILE_BYTES);
        } catch (RuntimeException e) {
            log.warn("merchant feed file unavailable: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
