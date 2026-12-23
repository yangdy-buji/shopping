package com.yuanyuan.web.buyer.catalog;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.HomeApi;
import com.yuanyuan.search.api.SearchApi;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.web.buyer.analytics.FunnelRecorder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开的导购接口（未登录可用，不读会话）：首页楼层、前台类目树、搜索与类目列表。
 * 缓存按买家端前端架构 §2：首页与类目 CDN 60 秒；搜索结果不缓存。/api/buyer/v1/catalog 下的 GET 不下发 XSRF Cookie（见 CsrfFilter），
 * 可缓存响应不带 Set-Cookie。
 */
@Tag(name = "buyer-catalog")
@RestController
@RequestMapping("/api/buyer/v1/catalog")
@PublicEndpoint
class CatalogController {

    private static final CacheControl PUBLIC_60S =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(60));

    private final SearchApi search;
    private final FunnelRecorder funnel;
    private final HomeApi home;

    CatalogController(SearchApi search, HomeApi home, FunnelRecorder funnel) {
        this.search = search;
        this.funnel = funnel;
        this.home = home;
    }

    record MoneyDto(String amount, String currency) {
        static MoneyDto of(Money m) {
            return m == null
                    ? null
                    : new MoneyDto(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /** id 一律字符串；priceHidden 时不返回价格与划线价（列表显示“加入购物车查看价格”）。 */
    record ItemCard(
            String productId,
            String familyId,
            String slug,
            String lowestOfferId,
            String title,
            String mainImage,
            String brandName,
            MoneyDto minPrice,
            MoneyDto minStrikePrice,
            boolean priceHidden,
            int offerCount,
            int variantCount,
            boolean inStock,
            boolean hasInstallService,
            List<String> tags,
            /** 履约类型；列表只对纯 PHYSICAL 显示“加入购物车”（变更 iteration-5 #690）。 */
            List<String> fulfillmentTypes) {

        static ItemCard of(SearchApi.ItemCardView v) {
            return new ItemCard(
                    String.valueOf(v.productId()),
                    String.valueOf(v.familyId()),
                    v.slug(),
                    String.valueOf(v.lowestOfferId()),
                    v.title(),
                    v.mainImage(),
                    v.brandName(),
                    MoneyDto.of(v.minPrice()),
                    MoneyDto.of(v.minStrikePrice()),
                    v.priceHidden(),
                    v.offerCount(),
                    v.variantCount(),
                    v.inStock(),
                    v.hasInstallService(),
                    v.tags(),
                    v.fulfillmentTypes());
        }
    }

    record FacetBucket(String value, String label, long count) {}

    record Facet(String name, String key, List<FacetBucket> buckets) {}

    record SearchResponse(
            long total,
            int page,
            int size,
            List<ItemCard> items,
            List<Facet> facets,
            boolean relaxedQuery,
            String didYouMean,
            String redirectUrl,
            boolean degraded,
            PromotionFilter promotion,
            CouponFilter coupon) {}

    /**
     * 按券筛选时的说明（cn-#56）：券模板可用时返回；带了 coupon 参数但券模板未启用或不存在时为空且结果为空。
     *
     * @param id 券模板 id（字符串）
     * @param label 券名（与“我的券”里的名称相同）
     */
    record CouponFilter(String id, String label) {}

    /**
     * 按活动筛选时的活动说明（变更 iteration-5 #760）：活动生效时返回，结果页标题 “Items in this promotion: {label}”；
     * 带了 promotion 参数但活动未生效或不存在时为空且结果为空。
     *
     * @param id 字符串 id（与其余 id 一致）
     * @param label 买家可见的活动说明，如 “Save $10 on $150+”
     */
    record PromotionFilter(String id, String label) {}

    /** @param targetCategoryId 可直达的前台类目（字符串 id），没有为空 */
    record SuggestEntry(String text, String targetCategoryId, String targetCategoryName) {}

    record SuggestResponse(List<SuggestEntry> items) {}

    record CategoryNode(
            String id, String parentId, String name, String slug, String image, List<CategoryNode> children) {
        static CategoryNode of(SearchApi.CategoryNodeView v) {
            return new CategoryNode(
                    String.valueOf(v.id()),
                    v.parentId() == null ? null : String.valueOf(v.parentId()),
                    v.name(),
                    v.slug(),
                    v.image(),
                    v.children().stream().map(CategoryNode::of).toList());
        }
    }

    record Banner(String image, String alt, String link) {}

    record CategoryEntry(String id, String name, String slug, String image) {}

    record Floor(
            String id,
            FloorType type,
            String title,
            List<Banner> banners,
            List<CategoryEntry> categories,
            List<ItemCard> items) {}

    /**
     * @param hero 首屏文案（后台“首屏文案”当前生效的一条，变更 iteration-5 #1045）；没有配置或不是首页时为 null，客户端用内置文案
     */
    record HomeResponse(String page, List<Floor> floors, Hero hero) {}

    /** 首屏文案，都是纯文本；除 titleLine1 外都可能为 null。ctaLink 是站内路径或 https。 */
    record Hero(String eyebrow, String titleLine1, String titleLine2, String body, String ctaLabel, String ctaLink) {}

    @Operation(summary = "首页楼层（已发布且在生效时间内；商品楼层已解析为卡片）")
    @GetMapping("/home")
    ResponseEntity<HomeResponse> home(@RequestParam(defaultValue = "HOME") String page) {
        HomeApi.HomeView v = home.getHome(page);
        List<Floor> floors = v.floors().stream()
                .map(f -> new Floor(
                        String.valueOf(f.id()),
                        f.type(),
                        f.title(),
                        f.banners() == null
                                ? null
                                : f.banners().stream()
                                        .map(b -> new Banner(b.image(), b.alt(), b.link()))
                                        .toList(),
                        f.categories() == null
                                ? null
                                : f.categories().stream()
                                        .map(c -> new CategoryEntry(
                                                String.valueOf(c.id()), c.name(), c.slug(), c.image()))
                                        .toList(),
                        f.items() == null
                                ? null
                                : f.items().stream().map(ItemCard::of).toList()))
                .toList();
        Hero hero = "HOME".equals(v.page())
                ? home.currentHero()
                        .map(h -> new Hero(
                                h.eyebrow(), h.titleLine1(), h.titleLine2(), h.body(), h.ctaLabel(), h.ctaLink()))
                        .orElse(null)
                : null;
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(new HomeResponse(v.page(), floors, hero));
    }

    @Operation(summary = "前台类目树")
    @GetMapping("/categories")
    ResponseEntity<List<CategoryNode>> categories() {
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_60S)
                .body(search.categoryTree().stream().map(CategoryNode::of).toList());
    }

    @Operation(
            summary = "搜索与类目列表（按款折叠）",
            description = "attr 形如 attrId:valueId，可重复；同一属性多个值为“或”，不同属性为“且”。tag 为标签 code，可重复，多个为“且”，只接受买家可见的标签。"
                    + "promotion 为活动 id（购物车凑单提示 “Shop qualifying items”）：只返回该活动适用范围内的商品，"
                    + "活动未生效或不存在时返回空结果且 promotion 为空。"
                    + "coupon 为券模板 id（券详情页“适用商品”）：只返回该券适用范围内的商品，券模板未启用或不存在时返回空结果且 coupon 为空；"
                    + "promotion 与 coupon 不能同时传。page × size ≤ 1000，size ≤ 48。")
    @GetMapping("/search")
    ResponseEntity<SearchResponse> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) List<String> brand,
            @RequestParam(required = false) BigDecimal minPrice,
            @RequestParam(required = false) BigDecimal maxPrice,
            @RequestParam(required = false) List<String> attr,
            @RequestParam(required = false) Boolean inStock,
            @RequestParam(required = false) String fulfillmentType,
            @RequestParam(required = false) String deliveryBy,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "24") int size,
            @RequestParam(required = false) List<String> tag,
            @RequestParam(required = false) String promotion,
            @RequestParam(required = false) String coupon,
            jakarta.servlet.http.HttpServletRequest http) {
        boolean byCoupon = coupon != null && !coupon.isBlank();
        if (byCoupon && promotion != null && !promotion.isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        SearchApi.SearchResultView r = search.search(new SearchApi.SearchQuery(
                q,
                categoryId == null || categoryId.isBlank() ? null : parseId(categoryId),
                brand == null
                        ? null
                        : brand.stream().map(CatalogController::parseId).toList(),
                minPrice,
                maxPrice,
                attrs(attr),
                Boolean.TRUE.equals(inStock),
                blankToNull(fulfillmentType),
                blankToNull(deliveryBy),
                sort(sort),
                page,
                size,
                tag == null ? List.of() : tag,
                promotion == null || promotion.isBlank() ? null : parseId(promotion),
                byCoupon ? parseId(coupon) : null));
        SearchResponse body = new SearchResponse(
                r.total(),
                r.page(),
                r.size(),
                r.items().stream().map(ItemCard::of).toList(),
                r.facets().stream()
                        .map(f -> new Facet(
                                f.name(),
                                f.key(),
                                f.buckets().stream()
                                        .map(b -> new FacetBucket(b.value(), b.label(), b.count()))
                                        .toList()))
                        .toList(),
                r.relaxedQuery(),
                r.didYouMean(),
                r.redirectUrl(),
                r.degraded(),
                byCoupon || r.promotion() == null
                        ? null
                        : new PromotionFilter(
                                String.valueOf(r.promotion().id()),
                                r.promotion().label()),
                !byCoupon || r.promotion() == null
                        ? null
                        : new CouponFilter(
                                String.valueOf(r.promotion().id()),
                                r.promotion().label()));
        searchNoResult(http, q, page, r);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    /**
     * 漏斗变点 search_no_result（平台 SPI K2）：有搜索词的第一页、没有结果（含放宽后仍为空）、未降级时记一条；只送词的哈希（搜索词可能含个人信息）。
     * 只写分析模块的发件箱，失败不影响搜索。
     */
    private void searchNoResult(
            jakarta.servlet.http.HttpServletRequest http, String q, int page, SearchApi.SearchResultView r) {
        if (q == null || q.isBlank() || page != 1 || r.total() > 0 || r.degraded()) {
            return;
        }
        funnel.record(
                http,
                "search_no_result",
                java.util.Map.of("term_hash", com.yuanyuan.analytics.api.ServerEventApi.termHash(q)),
                null);
    }

    @Operation(
            operationId = "catalogSearchSuggest",
            summary = "搜索联想词",
            description = "词源：运营干预词、热搜词、类目名、商品标题与品牌。OpenSearch 不可用时返回空列表，不报错。limit 上限 10。")
    @GetMapping("/search/suggest")
    ResponseEntity<SuggestResponse> suggest(@RequestParam String q, @RequestParam(defaultValue = "8") int limit) {
        List<SuggestEntry> items = search.suggest(q, limit).stream()
                .map(i -> new SuggestEntry(
                        i.text(),
                        i.targetCategoryId() == null ? null : String.valueOf(i.targetCategoryId()),
                        i.targetCategoryName()))
                .toList();
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(new SuggestResponse(items));
    }

    @Operation(operationId = "catalogSearchHotTerms", summary = "热搜词（运营配置 + 统计合成）")
    @GetMapping("/search/hot")
    ResponseEntity<List<String>> hotTerms(@RequestParam(defaultValue = "10") int limit) {
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(search.hotTerms(limit));
    }

    @Operation(
            operationId = "catalogSearchClick",
            summary = "搜索结果点击计数",
            description = "只累加按天汇总的 click_count，不关联买家、不读会话；用 GET 是因为页面跳转时要用 keepalive 发出且不需要 CSRF 令牌。")
    @GetMapping("/search/click")
    ResponseEntity<Void> click(@RequestParam String q) {
        search.recordClick(q);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @Operation(
            operationId = "catalogSitemapFile",
            summary = "sitemap 文件（买家站 /sitemap.xml 与 /sitemap-{name}.xml 回源）",
            description = "name 为 index、categories、pages 或 products-N；文件由 worker 定期生成写入对象存储。")
    @GetMapping(value = "/sitemaps/{name}", produces = MediaType.APPLICATION_XML_VALUE)
    ResponseEntity<byte[]> sitemap(@PathVariable String name) {
        return search.sitemapFile(name)
                .map(bytes -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(Duration.ofSeconds(0))
                                .cachePublic()
                                .sMaxAge(Duration.ofHours(1)))
                        .body(bytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @Operation(
            operationId = "catalogMerchantFeedFile",
            summary = "Google Merchant Center 商品 feed（买家站 /feeds/{name} 回源）",
            description = "name 只接受 google-merchant.xml；文件由 worker 定期生成写入对象存储。开关 search.merchant-feed 关闭或尚未生成时 404。")
    @GetMapping(value = "/feeds/{name}", produces = MediaType.APPLICATION_XML_VALUE)
    ResponseEntity<byte[]> merchantFeed(@PathVariable String name) {
        return search.merchantFeedFile(name)
                .map(bytes -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(Duration.ofSeconds(0))
                                .cachePublic()
                                .sMaxAge(Duration.ofHours(1)))
                        .body(bytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    static Map<Long, List<Long>> attrs(List<String> raw) {
        Map<Long, List<Long>> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        for (String s : raw) {
            for (String part : s.split(",")) {
                int i = part.indexOf(':');
                if (i <= 0) {
                    throw new BizException(
                            CommonError.COMMON_INVALID_ARGUMENT,
                            MessageText.variant(
                                    CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.attrMustBeAttrIdValueId"));
                }
                out.computeIfAbsent(parseId(part.substring(0, i)), k -> new java.util.ArrayList<>())
                        .add(parseId(part.substring(i + 1)));
            }
        }
        return out;
    }

    static SortType sort(String s) {
        if (s == null || s.isBlank()) {
            return SortType.RELEVANCE;
        }
        try {
            return SortType.valueOf(s.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.unknownSort"));
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static long parseId(String id) {
        try {
            return Long.parseLong(id.strip());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.invalidIdLower"));
        }
    }
}
