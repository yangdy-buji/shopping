package com.yuanyuan.search.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.promotion.api.PromotionQueryApi;
import com.yuanyuan.promotion.api.PromotionQueryApi.QualifyingScopeView;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.search.api.SearchApi;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.domain.PromotionScopeFilter;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.domain.TermRuleSet;
import com.yuanyuan.search.infrastructure.ItemSearcher;
import com.yuanyuan.search.infrastructure.ItemSearcher.Criteria;
import com.yuanyuan.search.infrastructure.ItemSearcher.Result;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 买家搜索与类目列表：前台类目展开为后台类目作为过滤条件；零结果时减少匹配词重试一次，仍无结果给出“Did you mean”。
 *
 * <ul>
 *   <li>搜索词干预（{@link TermRuleCache}）：REDIRECT 与整词 BLOCK 不查索引；隐藏商品按款排除；PIN、BOOST、BURY 只在综合排序生效
 *   <li>OpenSearch 不可用或熔断打开：走 {@link DegradedSearch}，结果带 degraded 标志；降级也失败才返回 SEARCH_UNAVAILABLE（503）
 *   <li>查询统计（{@link QueryStatRecorder}）：只计无筛选的关键词首屏，零结果指减词重试之后；不把查询词写进日志
 * </ul>
 */
@Service
class SearchService implements SearchApi {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);
    static final int KEYWORD_MAX = 128;
    static final String FORCE_DEGRADED_FLAG = "search.force-degraded";

    private final ItemSearcher searcher;
    private final CategoryCache categories;
    private final TermRuleCache rules;
    private final QueryStatRecorder stats;
    private final DegradedSearch degraded;
    private final SuggestService suggest;
    private final SitemapService sitemap;
    private final FeatureFlags flags;
    private final SearchMetrics metrics;
    private final com.yuanyuan.config.api.ExtDefinitionQueryApi definitions;
    private final PromotionQueryApi promotions;

    SearchService(
            ItemSearcher searcher,
            CategoryCache categories,
            TermRuleCache rules,
            QueryStatRecorder stats,
            DegradedSearch degraded,
            SuggestService suggest,
            SitemapService sitemap,
            FeatureFlags flags,
            SearchMetrics metrics) {
        this(searcher, categories, rules, stats, degraded, suggest, sitemap, flags, metrics, null);
    }

    SearchService(
            ItemSearcher searcher,
            CategoryCache categories,
            TermRuleCache rules,
            QueryStatRecorder stats,
            DegradedSearch degraded,
            SuggestService suggest,
            SitemapService sitemap,
            FeatureFlags flags,
            SearchMetrics metrics,
            com.yuanyuan.config.api.ExtDefinitionQueryApi definitions) {
        this(searcher, categories, rules, stats, degraded, suggest, sitemap, flags, metrics, definitions, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    SearchService(
            ItemSearcher searcher,
            CategoryCache categories,
            TermRuleCache rules,
            QueryStatRecorder stats,
            DegradedSearch degraded,
            SuggestService suggest,
            SitemapService sitemap,
            FeatureFlags flags,
            SearchMetrics metrics,
            com.yuanyuan.config.api.ExtDefinitionQueryApi definitions,
            PromotionQueryApi promotions) {
        this.definitions = definitions;
        this.promotions = promotions;
        this.searcher = searcher;
        this.categories = categories;
        this.rules = rules;
        this.stats = stats;
        this.degraded = degraded;
        this.suggest = suggest;
        this.sitemap = sitemap;
        this.flags = flags;
        this.metrics = metrics;
    }

    /**
     * 买家搜索：只保留买家可见的标签，校验分页（过深抛 SEARCH_PAGE_TOO_DEEP），按券与按活动筛选不能同时给。
     * 券模板或活动的范围取不到、搜索词规则屏蔽、前台类目不存在时返回空结果；规则命中跳转时只返回跳转地址。
     * 开关 search.force-degraded 打开或 OpenSearch 不可用时走降级搜索（降级结果不计统计），否则走索引搜索。
     * 只有无筛选、默认排序的关键词第 1 页计入搜索统计（并记是否零结果）。
     */
    @Override
    public SearchResultView search(SearchQuery query) {
        SearchQuery q = visibleTags(query);
        validate(q);
        PromotionScopeFilter promotion = null;
        if (q.couponTemplateId() != null) {
            // 按券适用范围筛选（cn-#56）：与按活动筛选同一套条件；券模板未启用或不存在同样给空结果
            Optional<PromotionScopeFilter> resolved = couponFilter(q.couponTemplateId());
            if (resolved.isEmpty()) {
                return empty(q);
            }
            promotion = resolved.get();
        } else if (q.promotionId() != null) {
            // 活动未生效或不存在：空结果、不带活动说明（买家端显示“活动已结束”），不退化为不过滤（变更 iteration-5 #760）
            Optional<PromotionScopeFilter> resolved = promotionFilter(q.promotionId());
            if (resolved.isEmpty()) {
                return empty(q);
            }
            promotion = resolved.get();
        }
        PromotionInfo info = promotion == null ? null : new PromotionInfo(promotion.promotionId(), promotion.label());
        String keyword = keyword(q);
        String normalized = SearchTerms.normalize(keyword);
        TermRuleSet.Applied applied = rules.match(normalized);
        boolean counted = countsAsQuery(q, normalized);
        if (applied.redirectUrl() != null) {
            if (counted) {
                stats.recordSearch(normalized, false);
            }
            return new SearchResultView(
                    0, q.page(), q.size(), List.of(), List.of(), false, null, applied.redirectUrl(), false);
        }
        if (applied.blocked()) {
            // 运营主动屏蔽：不算“零结果”缺口，不进零结果报表
            if (counted) {
                stats.recordSearch(normalized, false);
            }
            return empty(q);
        }
        CategoryTree tree = categories.tree();
        Collection<Long> backend = null;
        if (q.frontendCategoryId() != null) {
            if (tree.find(q.frontendCategoryId()).isEmpty()) {
                return empty(q);
            }
            backend = tree.backendCategoryIds(q.frontendCategoryId());
        }
        Map<Long, String> categoryFacet = new LinkedHashMap<>();
        for (FrontendCategory child : tree.childrenOf(q.frontendCategoryId())) {
            categoryFacet.put(child.id(), child.name());
        }
        if (flags.isOn(FORCE_DEGRADED_FLAG)) {
            metrics.degraded(SearchMetrics.FORCED);
            return degraded.search(q, keyword, backend, applied.hiddenFamilyIds(), promotion)
                    .withPromotion(info);
        }
        try {
            SearchResultView view = indexed(q, keyword, backend, categoryFacet, applied, promotion)
                    .withPromotion(info);
            if (counted) {
                stats.recordSearch(normalized, view.total() == 0);
            }
            return view;
        } catch (OpenSearchUnavailableException e) {
            // 只记录原因，不写查询词；降级结果不计入统计（零结果不可信）
            log.warn("search degraded: {}", e.getMessage());
            metrics.degraded(SearchMetrics.UNAVAILABLE);
            return degraded.search(q, keyword, backend, applied.hiddenFamilyIds(), promotion)
                    .withPromotion(info);
        }
    }

    /** 营销活动范围 → 搜索条件；没有营销模块（测试装配）时视为活动不存在。 */
    private Optional<PromotionScopeFilter> promotionFilter(long promotionId) {
        if (promotions == null) {
            return Optional.empty();
        }
        return promotions.qualifyingScope(promotionId).map(SearchService::scopeFilter);
    }

    private Optional<PromotionScopeFilter> couponFilter(long templateId) {
        if (promotions == null) {
            return Optional.empty();
        }
        return promotions.couponQualifyingScope(templateId).map(SearchService::scopeFilter);
    }

    /**
     * 与营销 ScopeMatcher 同口径：包含条件取并集，offer 级范围用营销换算好的所属产品；履约类型、排除原样带过来。
     * 服务子行与订阅续费的限制在搜索里没有对应（服务产品不进索引）。
     */
    static PromotionScopeFilter scopeFilter(QualifyingScopeView v) {
        ScopeRule s = v.scope();
        boolean restricted = s != null
                && (nonEmpty(s.categoryIds())
                        || nonEmpty(s.brandIds())
                        || nonEmpty(s.productIds())
                        || nonEmpty(s.offerIds())
                        || nonEmpty(s.tagCodes()));
        Set<Long> products = new HashSet<>(v.offerProductIds());
        Set<Long> excluded = new HashSet<>(v.excludedOfferProductIds());
        if (s != null && s.productIds() != null) {
            products.addAll(s.productIds());
        }
        if (s != null && s.excludeProductIds() != null) {
            excluded.addAll(s.excludeProductIds());
        }
        return new PromotionScopeFilter(
                v.promotionId(),
                v.label(),
                v.sellerId(),
                s == null ? null : s.fulfillmentTypes(),
                restricted,
                s == null ? null : s.categoryIds(),
                s == null ? null : s.brandIds(),
                products,
                s == null ? null : s.tagCodes(),
                excluded,
                s == null ? null : s.excludeTagCodes());
    }

    private static boolean nonEmpty(Collection<?> c) {
        return c != null && !c.isEmpty();
    }

    private static void validate(SearchQuery q) {
        if (q.page() < 1 || q.size() < 1 || q.size() > MAX_SIZE) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.pageRange"));
        }
        if (q.promotionId() != null && q.couponTemplateId() != null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        if ((long) q.page() * q.size() > MAX_WINDOW) {
            throw new BizException(SearchError.SEARCH_PAGE_TOO_DEEP);
        }
    }

    /** 买家能用的标签（code → 展示名）：生效、kind = TAG、buyer_visible。展示名由 code 生成（定义表没有展示名字段，与属性选项同口径）。 */
    Map<String, String> buyerTags() {
        if (definitions == null) {
            return Map.of();
        }
        Map<String, String> out = new java.util.TreeMap<>();
        definitions.all().forEach((code, d) -> {
            if (d.effective() && "TAG".equals(d.kind()) && d.buyerVisible()) {
                out.put(code, tagLabel(code));
            }
        });
        return out;
    }

    /** plat.final_sale → Final sale。 */
    static String tagLabel(String code) {
        String tail = code.substring(code.lastIndexOf('.') + 1).replace('_', ' ');
        return tail.isEmpty() ? code : Character.toUpperCase(tail.charAt(0)) + tail.substring(1);
    }

    /** 只留买家能用的标签：内部标签不能被探测，传了等于没传。 */
    private SearchQuery visibleTags(SearchQuery q) {
        if (q.tags() == null || q.tags().isEmpty()) {
            return q;
        }
        Map<String, String> allowed = buyerTags();
        return q.withTags(
                q.tags().stream().filter(allowed::containsKey).distinct().toList());
    }

    private static String keyword(SearchQuery q) {
        String keyword = q.keyword() == null ? null : q.keyword().strip();
        return keyword != null && keyword.length() > KEYWORD_MAX ? keyword.substring(0, KEYWORD_MAX) : keyword;
    }

    /** 只计无筛选、默认排序的关键词首屏：翻页与细化不是新的查询，筛选导致的零结果也不是选品缺口。 */
    private static boolean countsAsQuery(SearchQuery q, String normalized) {
        return !normalized.isEmpty()
                && q.page() == 1
                && q.frontendCategoryId() == null
                && (q.brandIds() == null || q.brandIds().isEmpty())
                && q.minPrice() == null
                && q.maxPrice() == null
                && (q.attrFilters() == null || q.attrFilters().isEmpty())
                && !q.inStockOnly()
                && q.fulfillmentType() == null
                && q.deliveryBy() == null
                && (q.tags() == null || q.tags().isEmpty())
                && q.promotionId() == null
                && q.couponTemplateId() == null
                && (q.sort() == null || q.sort() == SortType.RELEVANCE);
    }

    private SearchResultView indexed(
            SearchQuery q,
            String keyword,
            Collection<Long> backend,
            Map<Long, String> categoryFacet,
            TermRuleSet.Applied applied,
            PromotionScopeFilter promotion) {
        SortType sort = q.sort() == null ? SortType.RELEVANCE : q.sort();
        boolean relevance = sort == SortType.RELEVANCE;
        List<ItemCardView> pinned = relevance ? pinnedCards(q, backend, applied, promotion) : List.of();
        List<Long> excluded = new ArrayList<>(applied.hiddenFamilyIds());
        pinned.forEach(c -> excluded.add(c.familyId()));
        // 置顶占据最前面的位置：第 1 页少取、后面的页前移，翻页不重复也不漏
        int from = Math.max(0, (q.page() - 1) * q.size() - pinned.size());
        int size = q.page() == 1 ? Math.max(0, q.size() - pinned.size()) : q.size();
        Criteria strict = new Criteria(
                keyword,
                false,
                backend,
                q.brandIds(),
                q.minPrice(),
                q.maxPrice(),
                q.attrFilters(),
                q.inStockOnly(),
                q.fulfillmentType(),
                q.deliveryBy(),
                null,
                sort,
                from,
                size,
                categoryFacet,
                false,
                excluded,
                relevance ? applied.boosts() : List.of(),
                q.tags(),
                buyerTags(),
                promotion);
        Result r = searcher.search(strict);
        boolean relaxed = false;
        String didYouMean = null;
        if (r.total() == 0 && pinned.isEmpty() && keyword != null && !keyword.isEmpty() && q.page() == 1) {
            Result retry = searcher.search(withRelaxed(strict));
            didYouMean = retry.didYouMean();
            if (retry.total() > 0) {
                r = retry;
                relaxed = true;
            }
        }
        List<ItemCardView> items = r.items();
        if (q.page() == 1 && !pinned.isEmpty()) {
            items = new ArrayList<>(pinned);
            items.addAll(r.items());
        }
        return new SearchResultView(
                r.total() + pinned.size(), q.page(), q.size(), items, r.facets(), relaxed, didYouMean, null, false);
    }

    /** 置顶商品：同样要满足当前筛选，不可索引的自然跳过；按配置顺序，同款只留第一个。翻页也要算（决定排除与偏移）。 */
    private List<ItemCardView> pinnedCards(
            SearchQuery q, Collection<Long> backend, TermRuleSet.Applied applied, PromotionScopeFilter promotion) {
        if (applied.pinnedProductIds().isEmpty()) {
            return List.of();
        }
        List<Long> ids = applied.pinnedProductIds();
        Result r = searcher.search(new Criteria(
                null,
                false,
                backend,
                q.brandIds(),
                q.minPrice(),
                q.maxPrice(),
                q.attrFilters(),
                q.inStockOnly(),
                q.fulfillmentType(),
                q.deliveryBy(),
                ids,
                SortType.RELEVANCE,
                0,
                ids.size(),
                null,
                false,
                applied.hiddenFamilyIds(),
                List.of(),
                q.tags(),
                null,
                promotion));
        List<ItemCardView> out = new ArrayList<>();
        for (Long id : ids) {
            r.items().stream()
                    .filter(i -> i.productId() == id)
                    .findFirst()
                    .filter(c -> out.stream().noneMatch(o -> o.familyId() == c.familyId()))
                    .ifPresent(out::add);
        }
        return out;
    }

    private static Criteria withRelaxed(Criteria c) {
        return new Criteria(
                c.keyword(),
                true,
                c.backendCategoryIds(),
                c.brandIds(),
                c.minPrice(),
                c.maxPrice(),
                c.attrFilters(),
                c.inStockOnly(),
                c.fulfillmentType(),
                c.deliveryBy(),
                null,
                c.sort(),
                c.from(),
                c.size(),
                c.categoryFacet(),
                true,
                c.excludedFamilyIds(),
                c.boosts(),
                c.tags(),
                c.tagFacet(),
                c.promotion());
    }

    private static SearchResultView empty(SearchQuery q) {
        return new SearchResultView(0, q.page(), q.size(), List.of(), List.of(), false, null, null, false);
    }

    @Override
    public List<CategoryNodeView> categoryTree() {
        return categories.tree().toViews();
    }

    @Override
    public List<CategoryCrumb> categoryTrail(long backendCategoryId) {
        return categories.tree().trailFor(backendCategoryId).stream()
                .map(c -> new CategoryCrumb(c.id(), c.name(), c.slug()))
                .toList();
    }

    @Override
    public List<SuggestItem> suggest(String prefix, int limit) {
        return suggest.suggest(prefix, limit);
    }

    @Override
    public List<String> hotTerms(int limit) {
        return suggest.hotTerms(limit);
    }

    @Override
    public void recordClick(String query) {
        stats.recordClick(query);
    }

    @Override
    public Optional<byte[]> sitemapFile(String name) {
        return sitemap.file(name);
    }

    private MerchantFeedService merchantFeed;

    /** 商品 feed（K4）；setter 注入，避免改动既有构造器的调用方。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMerchantFeed(MerchantFeedService merchantFeed) {
        this.merchantFeed = merchantFeed;
    }

    @Override
    public Optional<byte[]> merchantFeedFile(String name) {
        return merchantFeed == null ? Optional.empty() : merchantFeed.file(name);
    }

    /** 按 id 取卡片（首页商品楼层），保持给定顺序，不在索引中的跳过。 */
    List<ItemCardView> cardsByIds(List<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        try {
            Result r = searcher.search(new Criteria(
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    null,
                    null,
                    productIds,
                    SortType.RELEVANCE,
                    0,
                    productIds.size(),
                    null,
                    false));
            List<ItemCardView> out = new ArrayList<>();
            for (Long id : productIds) {
                r.items().stream().filter(i -> i.productId() == id).findFirst().ifPresent(out::add);
            }
            return out;
        } catch (OpenSearchUnavailableException e) {
            log.warn("search unavailable for home floor: {}", e.getMessage());
            return List.of();
        }
    }

    @Override
    public List<ItemCardView> similarItems(long categoryId, long excludeFamilyId, int limit) {
        if (limit < 1 || limit >= MAX_SIZE) {
            return List.of();
        }
        Criteria c = new Criteria(
                null,
                false,
                List.of(categoryId),
                null,
                null,
                null,
                null,
                true,
                null,
                null,
                null,
                SortType.RELEVANCE,
                0,
                limit + 1,
                new LinkedHashMap<>(),
                false);
        try {
            // 按款折叠，每款一条：多取一条，排除当前款后截断
            return searcher.search(c).items().stream()
                    .filter(i -> i.familyId() != excludeFamilyId)
                    .limit(limit)
                    .toList();
        } catch (OpenSearchUnavailableException e) {
            log.warn("search unavailable for similar items: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 按条件取卡片（首页商品楼层的 query 配置）；失败时返回空，楼层不展示。不走干预规则、不计查询统计、不降级
     * （楼层是运营配置的固定内容，不是买家的查询）。
     */
    List<ItemCardView> cardsByQuery(String keyword, Long frontendCategoryId, SortType sort, int limit) {
        SearchQuery q =
                new SearchQuery(keyword, frontendCategoryId, null, null, null, null, false, null, null, sort, 1, limit);
        try {
            validate(q);
            CategoryTree tree = categories.tree();
            Collection<Long> backend = null;
            if (frontendCategoryId != null) {
                if (tree.find(frontendCategoryId).isEmpty()) {
                    return List.of();
                }
                backend = tree.backendCategoryIds(frontendCategoryId);
            }
            return indexed(q, keyword(q), backend, new LinkedHashMap<>(), TermRuleSet.Applied.NONE, null)
                    .items();
        } catch (BizException | OpenSearchUnavailableException e) {
            return List.of();
        }
    }

    Optional<FrontendCategory> category(long id) {
        return categories.tree().find(id);
    }
}
