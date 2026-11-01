package com.yuanyuan.search.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 楼层内容校验与规范化（保存时执行）。id 一律规范为字符串；链接与图片只允许站内相对路径或 https，
 * 拒绝 javascript: / data: 等（买家端会把它渲染成 href / src）。
 */
public final class FloorContent {

    public static final int MAX_BANNERS = 10;
    public static final int MAX_CATEGORIES = 24;
    public static final int MAX_PRODUCTS = 48;
    public static final int DEFAULT_LIMIT = 12;

    private FloorContent() {}

    /** 解析出的商品楼层配置：productIds 与 query 二选一。 */
    public record ProductList(List<Long> productIds, String keyword, Long categoryId, SortType sort, int limit) {}

    public record Banner(String image, String alt, String link) {}

    public static Map<String, Object> normalize(FloorType type, Map<String, Object> content) {
        Map<String, Object> c = content == null ? Map.of() : content;
        Map<String, Object> out = new LinkedHashMap<>();
        switch (type) {
            case BANNER -> {
                List<Map<String, Object>> items = new ArrayList<>();
                for (Banner b : banners(c)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("image", b.image());
                    m.put("alt", b.alt());
                    if (b.link() != null) {
                        m.put("link", b.link());
                    }
                    items.add(m);
                }
                out.put("items", items);
            }
            case CATEGORY_ENTRY ->
                out.put(
                        "categoryIds",
                        categoryIds(c).stream().map(String::valueOf).toList());
            case PRODUCT_LIST -> {
                ProductList p = productList(c);
                if (p.productIds() != null) {
                    out.put(
                            "productIds",
                            p.productIds().stream().map(String::valueOf).toList());
                } else {
                    Map<String, Object> q = new LinkedHashMap<>();
                    if (p.keyword() != null) {
                        q.put("keyword", p.keyword());
                    }
                    if (p.categoryId() != null) {
                        q.put("categoryId", String.valueOf(p.categoryId()));
                    }
                    q.put("sort", p.sort().name());
                    out.put("query", q);
                    out.put("limit", p.limit());
                }
            }
            case RECENTLY_VIEWED, COUPON_ENTRY -> {}
        }
        return out;
    }

    public static List<Banner> banners(Map<String, Object> c) {
        List<?> items = list(c.get("items"));
        if (items.isEmpty() || items.size() > MAX_BANNERS) {
            throw invalid("banner items must be 1-" + MAX_BANNERS);
        }
        List<Banner> out = new ArrayList<>();
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> m)) {
                throw invalid("banner item must be an object");
            }
            String image = text(m.get("image"));
            String alt = text(m.get("alt"));
            String link = text(m.get("link"));
            if (image == null || !safeUrl(image)) {
                throw invalid("banner image must be an https or site-relative URL");
            }
            if (alt == null || alt.length() > 200) {
                throw invalid("banner alt text is required (max 200)");
            }
            if (link != null && !safeUrl(link)) {
                throw invalid("banner link must be an https or site-relative URL");
            }
            out.add(new Banner(image, alt, link));
        }
        return out;
    }

    public static List<Long> categoryIds(Map<String, Object> c) {
        List<Long> ids = ids(c.get("categoryIds"));
        if (ids.isEmpty() || ids.size() > MAX_CATEGORIES) {
            throw invalid("categoryIds must be 1-" + MAX_CATEGORIES);
        }
        return ids;
    }

    public static ProductList productList(Map<String, Object> c) {
        Object rawIds = c.get("productIds");
        if (rawIds != null && !list(rawIds).isEmpty()) {
            List<Long> ids = ids(rawIds);
            if (ids.size() > MAX_PRODUCTS) {
                throw invalid("productIds must be at most " + MAX_PRODUCTS);
            }
            return new ProductList(ids, null, null, SortType.RELEVANCE, ids.size());
        }
        if (!(c.get("query") instanceof Map<?, ?> q)) {
            throw invalid("product list needs productIds or query");
        }
        String keyword = text(q.get("keyword"));
        Long categoryId = q.get("categoryId") == null ? null : id(q.get("categoryId"));
        if (keyword == null && categoryId == null) {
            throw invalid("query needs a keyword or categoryId");
        }
        SortType sort;
        try {
            sort = q.get("sort") == null ? SortType.RELEVANCE : SortType.valueOf(String.valueOf(q.get("sort")));
        } catch (IllegalArgumentException e) {
            throw invalid("unknown sort");
        }
        int limit = c.get("limit") == null ? DEFAULT_LIMIT : (int) id(c.get("limit"));
        if (limit < 1 || limit > MAX_PRODUCTS) {
            throw invalid("limit must be 1-" + MAX_PRODUCTS);
        }
        return new ProductList(null, keyword, categoryId, sort, limit);
    }

    /** 站内相对路径（/ 开头且不是 //）或 https 绝对地址。 */
    static boolean safeUrl(String url) {
        if (url.length() > 1024 || url.chars().anyMatch(ch -> ch < 0x20 || ch == ' ')) {
            return false;
        }
        if (url.startsWith("/")) {
            return !url.startsWith("//") && !url.startsWith("/\\");
        }
        return url.regionMatches(true, 0, "https://", 0, 8) && url.length() > 8;
    }

    private static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }

    private static List<Long> ids(Object o) {
        List<Long> out = new ArrayList<>();
        for (Object v : list(o)) {
            long id = id(v);
            if (!out.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static long id(Object v) {
        try {
            long id = v instanceof Number n
                    ? n.longValue()
                    : Long.parseLong(String.valueOf(v).trim());
            if (id <= 0) {
                throw invalid("ids must be positive");
            }
            return id;
        } catch (NumberFormatException e) {
            throw invalid("invalid id: " + v);
        }
    }

    private static String text(Object o) {
        if (o == null) {
            return null;
        }
        String s = String.valueOf(o).strip();
        return s.isEmpty() ? null : s;
    }

    private static BizException invalid(String detail) {
        return new BizException(SearchError.CMS_FLOOR_CONTENT_INVALID, detail);
    }
}
