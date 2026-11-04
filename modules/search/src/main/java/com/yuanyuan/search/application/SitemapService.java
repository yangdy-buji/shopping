package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.SitemapXml;
import com.yuanyuan.search.domain.SitemapXml.Url;
import com.yuanyuan.search.infrastructure.SitemapEntryMapper;
import com.yuanyuan.search.infrastructure.SitemapEntryRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * sitemap（搜索与导购“SEO 与 sitemap”）：款页按事件增量维护 sitemap_entry，文件由 worker 定期生成写入对象存储，买家站经后端读取发布。
 *
 * <p>收录口径与索引不同：RETIRED 不进索引，但详情页仍是 200（“已停产”），保留 90 天；BLOCKED、不可搜索、全部下架立即移除。
 * 没有变化的文件不重写（按内容比较），所以“增量”的代价只是一次扫表。
 */
@Service
public class SitemapService {

    private static final Logger log = LoggerFactory.getLogger(SitemapService.class);
    static final String ACTIVE = "ACTIVE";
    static final String RETIRED = "RETIRED";
    static final Duration RETIRED_KEEP = Duration.ofDays(90);
    static final String LEGAL_PAGES_FLAG = "site.legal-pages";
    /** 与 buyer-web 的法律页路由一致。 */
    static final List<String> LEGAL_PATHS = List.of(
            "/contact",
            "/policies/privacy",
            "/policies/terms",
            "/policies/shipping",
            "/policies/returns",
            "/policies/accessibility",
            "/policies/intellectual-property",
            "/policies/notice-at-collection");

    private static final Pattern FILE_NAME = Pattern.compile("index|categories|pages|products-\\d{1,4}");
    private static final String PREFIX = "sitemap/";
    private static final String CONTENT_TYPE = "application/xml";
    private static final long MAX_FILE_BYTES = 60L * 1024 * 1024;
    private static final int PAGE = 5000;
    private static final int BATCH = 200;

    private final SitemapEntryMapper entries;
    private final SearchCatalogSource source;
    private final FeatureFlags flags;
    private final ObjectProvider<ObjectStorage> storage;
    private final CmsPageApi cmsPages;
    private final Clock clock;
    private final String baseUrl;
    private final Map<String, Integer> writtenHash = new HashMap<>();
    private int writtenShards;

    SitemapService(
            SitemapEntryMapper entries,
            SearchCatalogSource source,
            FeatureFlags flags,
            ObjectProvider<ObjectStorage> storage,
            CmsPageApi cmsPages,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl) {
        this.entries = entries;
        this.source = source;
        this.flags = flags;
        this.storage = storage;
        this.cmsPages = cmsPages;
        this.clock = clock;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    public record Summary(long active, long retired, boolean published) {}

    // ---------- 增量维护 ----------

    /** 事件入口：按产品找到款后刷新。@param contentChanged 产品内容变更（更新 lastmod）；offer 变更只在收录状态变化时更新 lastmod */
    public void onProduct(long productId, boolean contentChanged) {
        List<ProductForIndex> found = source.getProductsForIndex(List.of(productId));
        if (!found.isEmpty()) {
            refreshFamily(found.getFirst().familyId(), found, contentChanged);
        }
    }

    private void refreshFamily(long familyId, List<ProductForIndex> known, boolean contentChanged) {
        List<ProductForIndex> family = familyProducts(familyId, known);
        Desired desired = desired(family);
        LocalDateTime now = now();
        SitemapEntryRow row = entries.selectById(familyId);
        if (desired == null) {
            if (row != null) {
                entries.deleteById(familyId);
            }
            return;
        }
        if (RETIRED.equals(desired.state())) {
            // 从未收录或已移除的停产款不再加回；已收录的开始 90 天保留期
            if (row != null && ACTIVE.equals(row.state)) {
                entries.update(
                        null,
                        new UpdateWrapper<SitemapEntryRow>()
                                .eq("family_id", familyId)
                                .set("state", RETIRED)
                                .set("retired_at", now)
                                .set("lastmod", now)
                                .set("updated_at", now));
            }
            return;
        }
        if (row == null) {
            insert(familyId, desired.slug(), now);
        } else if (!ACTIVE.equals(row.state) || !desired.slug().equals(row.slug) || contentChanged) {
            entries.update(
                    null,
                    new UpdateWrapper<SitemapEntryRow>()
                            .eq("family_id", familyId)
                            .set("state", ACTIVE)
                            .set("slug", desired.slug())
                            .set("retired_at", null)
                            .set("lastmod", now)
                            .set("updated_at", now));
        }
    }

    private void insert(long familyId, String slug, LocalDateTime now) {
        SitemapEntryRow r = new SitemapEntryRow();
        r.familyId = familyId;
        r.slug = slug;
        r.state = ACTIVE;
        r.lastmod = now;
        r.createdAt = now;
        r.updatedAt = now;
        try {
            entries.insert(r);
        } catch (DuplicateKeyException e) {
            log.debug("sitemap entry {} inserted concurrently", familyId);
        }
    }

    private List<ProductForIndex> familyProducts(long familyId, List<ProductForIndex> known) {
        List<Long> ids = source.productIdsOfFamily(familyId);
        if (ids.isEmpty()) {
            return known;
        }
        List<ProductForIndex> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += BATCH) {
            out.addAll(source.getProductsForIndex(ids.subList(i, Math.min(i + BATCH, ids.size()))));
        }
        return out;
    }

    record Desired(String state, String slug) {}

    /** 款的收录状态：任一产品可搜索在售 → ACTIVE；否则任一产品停产 → RETIRED；其余（封禁、不可搜索、全部下架）不收录。 */
    static Desired desired(Collection<ProductForIndex> family) {
        for (ProductForIndex p : family) {
            if (!ItemDocumentFactory.eligibleOffers(p).isEmpty()) {
                return new Desired(ACTIVE, p.slug());
            }
        }
        for (ProductForIndex p : family) {
            if (RETIRED.equals(p.status()) && !ItemDocumentFactory.SERVICE.equals(p.productType())) {
                return new Desired(RETIRED, p.slug());
            }
        }
        return null;
    }

    // ---------- 每日全量校正 ----------

    /**
     * 补漏（事件丢失、上线前已有的商品）并清理保留期满的停产款。顺带清空“内容没变不重写”的记录：
     * 对象存储被恢复或清空后，最迟一天重新写全部文件。
     */
    public synchronized void reconcile() {
        writtenHash.clear();
        Set<Long> seen = new HashSet<>();
        LocalDateTime now = now();
        String cursor = null;
        do {
            CursorPage<Long> page = source.listIndexableProductIds(cursor, BATCH);
            Map<Long, ProductForIndex> eligible = new LinkedHashMap<>();
            for (ProductForIndex p : source.getProductsForIndex(page.items())) {
                if (!ItemDocumentFactory.eligibleOffers(p).isEmpty()) {
                    eligible.putIfAbsent(p.familyId(), p);
                }
            }
            seen.addAll(eligible.keySet());
            if (!eligible.isEmpty()) {
                Map<Long, SitemapEntryRow> rows = new HashMap<>();
                entries.selectByIds(eligible.keySet()).forEach(r -> rows.put(r.familyId, r));
                eligible.forEach((familyId, p) -> {
                    SitemapEntryRow row = rows.get(familyId);
                    if (row == null) {
                        insert(familyId, p.slug(), now);
                    } else if (!ACTIVE.equals(row.state) || !p.slug().equals(row.slug)) {
                        refreshFamily(familyId, List.of(p), false);
                    }
                });
            }
            cursor = page.nextCursor();
        } while (cursor != null);
        // 表里是 ACTIVE 但这轮没看到的款：逐个核实（通常只有事件丢失时才有）
        long after = 0;
        List<SitemapEntryRow> batch;
        do {
            batch = entries.selectList(new QueryWrapper<SitemapEntryRow>()
                    .eq("state", ACTIVE)
                    .gt("family_id", after)
                    .orderByAsc("family_id")
                    .last("LIMIT " + PAGE));
            for (SitemapEntryRow r : batch) {
                after = r.familyId;
                if (!seen.contains(r.familyId)) {
                    refreshFamily(r.familyId, List.of(), false);
                }
            }
        } while (batch.size() == PAGE);
        entries.delete(new QueryWrapper<SitemapEntryRow>()
                .eq("state", RETIRED)
                .lt("retired_at", LocalDateTime.ofInstant(clock.instant().minus(RETIRED_KEEP), ZoneOffset.UTC)));
    }

    // ---------- 生成 ----------

    /** 先写分片，最后写索引：读到新索引时分片一定已就绪。表为空时先校正一次（首次上线）。 */
    public synchronized void generate() {
        ObjectStorage store = storage.getIfAvailable();
        if (store == null) {
            log.warn("sitemap generation skipped: object storage not configured");
            return;
        }
        if (entries.selectCount(new QueryWrapper<>()) == 0) {
            reconcile();
        }
        List<Url> index = new ArrayList<>();
        int shards = writeProducts(store, index);
        write(store, "categories", SitemapXml.urlset(categoryUrls()));
        index.add(new Url(fileUrl("categories"), null));
        write(store, "pages", SitemapXml.urlset(pageUrls()));
        index.add(new Url(fileUrl("pages"), null));
        write(store, "index", SitemapXml.index(index));
        for (int i = shards + 1; i <= writtenShards; i++) {
            store.delete(PREFIX + "products-" + i + ".xml");
            writtenHash.remove("products-" + i);
        }
        writtenShards = shards;
    }

    private int writeProducts(ObjectStorage store, List<Url> index) {
        int shard = 0;
        long after = 0;
        List<Url> urls = new ArrayList<>();
        Instant newest = null;
        List<SitemapEntryRow> batch;
        do {
            batch = entries.selectList(new QueryWrapper<SitemapEntryRow>()
                    .gt("family_id", after)
                    .orderByAsc("family_id")
                    .last("LIMIT " + PAGE));
            for (SitemapEntryRow r : batch) {
                after = r.familyId;
                Instant lastmod = r.lastmod.toInstant(ZoneOffset.UTC);
                urls.add(new Url(baseUrl + "/p/" + r.slug + "-" + r.familyId, lastmod));
                newest = newest == null || lastmod.isAfter(newest) ? lastmod : newest;
                if (urls.size() == SitemapXml.MAX_URLS_PER_FILE) {
                    shard++;
                    flushShard(store, index, shard, urls, newest);
                    urls = new ArrayList<>();
                    newest = null;
                }
            }
        } while (batch.size() == PAGE);
        if (!urls.isEmpty()) {
            shard++;
            flushShard(store, index, shard, urls, newest);
        }
        return shard;
    }

    private void flushShard(ObjectStorage store, List<Url> index, int shard, List<Url> urls, Instant newest) {
        String name = "products-" + shard;
        write(store, name, SitemapXml.urlset(urls));
        index.add(new Url(fileUrl(name), newest));
    }

    /** 启用且有在售商品的前台类目（空类目页对搜索引擎是软 404）。 */
    List<Url> categoryUrls() {
        List<FrontendCategory> all = source.frontendCategories();
        CategoryTree tree = new CategoryTree(all);
        List<Url> urls = new ArrayList<>();
        for (FrontendCategory c : all) {
            Collection<Long> backend = tree.backendCategoryIds(c.id());
            if (!backend.isEmpty() && !source.searchCandidates(null, backend, 1).isEmpty()) {
                urls.add(new Url(baseUrl + "/c/" + c.slug() + "-" + c.id(), null));
            }
        }
        return urls;
    }

    /** 首页；帮助中心（目录与生效中的文章，变更 iteration-5 #293）；法律页受开关 site.legal-pages 控制（关闭时这些页面是 404，不列入）。 */
    List<Url> pageUrls() {
        List<Url> urls = new ArrayList<>();
        urls.add(new Url(baseUrl + "/", null));
        urls.add(new Url(baseUrl + "/help", null));
        cmsPages.listHelpPages().forEach(p -> urls.add(new Url(baseUrl + "/help/" + p.slug(), p.updatedAt())));
        if (flags.isOn(LEGAL_PAGES_FLAG)) {
            LEGAL_PATHS.forEach(p -> urls.add(new Url(baseUrl + p, null)));
        }
        return urls;
    }

    private void write(ObjectStorage store, String name, byte[] content) {
        int hash = Arrays.hashCode(content);
        Integer last = writtenHash.get(name);
        if (last != null && last == hash) {
            return;
        }
        store.put(PREFIX + name + ".xml", CONTENT_TYPE, content);
        writtenHash.put(name, hash);
    }

    private String fileUrl(String name) {
        return baseUrl + "/sitemap-" + name + ".xml";
    }

    // ---------- 读取 ----------

    /** @param name index、categories、pages 或 products-N；其余名字返回空（不拼进对象存储键） */
    public Optional<byte[]> file(String name) {
        ObjectStorage store = storage.getIfAvailable();
        if (store == null || name == null || !FILE_NAME.matcher(name).matches()) {
            return Optional.empty();
        }
        try {
            return store.get(PREFIX + name + ".xml", MAX_FILE_BYTES);
        } catch (RuntimeException e) {
            log.warn("sitemap file unavailable: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    Summary summary() {
        long active = entries.selectCount(new QueryWrapper<SitemapEntryRow>().eq("state", ACTIVE));
        long retired = entries.selectCount(new QueryWrapper<SitemapEntryRow>().eq("state", RETIRED));
        return new Summary(active, retired, file("index").isPresent());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
