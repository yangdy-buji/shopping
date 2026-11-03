package com.yuanyuan.search.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.search.api.SearchApi;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.infrastructure.ItemSearcher;
import com.yuanyuan.search.infrastructure.ItemSearcher.Criteria;
import com.yuanyuan.search.infrastructure.ItemSearcher.Result;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 买家搜索与类目列表：前台类目展开为后台类目作为过滤条件；零结果时减少匹配词重试一次，仍无结果给出“Did you mean”。
 * OpenSearch 不可用时返回 SEARCH_UNAVAILABLE（503）；设计中的 MySQL 降级查询需要商品模块提供查询接口，一期未做。
 */
@Service
class SearchService implements SearchApi {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);
    static final int KEYWORD_MAX = 128;

    private final ItemSearcher searcher;
    private final CategoryCache categories;

    SearchService(ItemSearcher searcher, CategoryCache categories) {
        this.searcher = searcher;
        this.categories = categories;
    }

    @Override
    public SearchResultView search(SearchQuery q) {
        if (q.page() < 1 || q.size() < 1 || q.size() > MAX_SIZE) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.pageRange"));
        }
        if ((long) q.page() * q.size() > MAX_WINDOW) {
            throw new BizException(SearchError.SEARCH_PAGE_TOO_DEEP);
        }
        String keyword = q.keyword() == null ? null : q.keyword().strip();
        if (keyword != null && keyword.length() > KEYWORD_MAX) {
            keyword = keyword.substring(0, KEYWORD_MAX);
        }
        CategoryTree tree = categories.tree();
        Collection<Long> backend = null;
        Map<Long, String> categoryFacet = new LinkedHashMap<>();
        if (q.frontendCategoryId() != null) {
            if (tree.find(q.frontendCategoryId()).isEmpty()) {
                return empty(q);
            }
            backend = tree.backendCategoryIds(q.frontendCategoryId());
        }
        for (FrontendCategory child : tree.childrenOf(q.frontendCategoryId())) {
            categoryFacet.put(child.id(), child.name());
        }
        int from = (q.page() - 1) * q.size();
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
                q.sort() == null ? SortType.RELEVANCE : q.sort(),
                from,
                q.size(),
                categoryFacet,
                false);
        try {
            Result r = searcher.search(strict);
            boolean relaxed = false;
            String didYouMean = null;
            if (r.total() == 0 && keyword != null && !keyword.isEmpty() && q.page() == 1) {
                Result retry = searcher.search(withRelaxed(strict));
                didYouMean = retry.didYouMean();
                if (retry.total() > 0) {
                    r = retry;
                    relaxed = true;
                }
            }
            return new SearchResultView(
                    r.total(), q.page(), q.size(), r.items(), r.facets(), relaxed, didYouMean, null);
        } catch (OpenSearchUnavailableException e) {
            log.warn("search unavailable: {}", e.getMessage());
            throw new BizException(SearchError.SEARCH_UNAVAILABLE);
        }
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
                true);
    }

    private static SearchResultView empty(SearchQuery q) {
        return new SearchResultView(0, q.page(), q.size(), List.of(), List.of(), false, null, null);
    }

    @Override
    public List<CategoryNodeView> categoryTree() {
        return categories.tree().toViews();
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

    /** 按条件取卡片（首页商品楼层的 query 配置）；失败时返回空，楼层不展示。 */
    List<ItemCardView> cardsByQuery(String keyword, Long frontendCategoryId, SortType sort, int limit) {
        try {
            return search(new SearchQuery(
                            keyword, frontendCategoryId, null, null, null, null, false, null, null, sort, 1, limit))
                    .items();
        } catch (BizException e) {
            return List.of();
        }
    }

    Optional<FrontendCategory> category(long id) {
        return categories.tree().find(id);
    }
}
