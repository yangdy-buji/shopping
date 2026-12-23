package com.yuanyuan.search.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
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
    /** 顶部公告文字上限（字符数）：一行能放下，手机上不折成三行。 */
    public static final int MAX_ANNOUNCEMENT_TEXT = 80;

    private FloorContent() {}

    /** 解析出的商品楼层配置：productIds 与 query 二选一。 */
    public record ProductList(List<Long> productIds, String keyword, Long categoryId, SortType sort, int limit) {}

    public record Banner(String image, String alt, String link) {}

    /** 顶部公告：纯文本一行，链接可选。 */
    public record Announcement(String text, String link) {}

    public static final int MAX_HERO_TITLE = 40;
    public static final int MAX_HERO_EYEBROW = 20;
    public static final int MAX_HERO_BODY = 120;
    public static final int MAX_HERO_CTA = 20;

    public record Hero(
            String eyebrow, String titleLine1, String titleLine2, String body, String ctaLabel, String ctaLink) {}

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
            case ANNOUNCEMENT -> {
                Announcement a = announcement(c);
                out.put("text", a.text());
                if (a.link() != null) {
                    out.put("link", a.link());
                }
            }
            case HERO -> {
                Hero h = hero(c);
                putIfPresent(out, "eyebrow", h.eyebrow());
                out.put("titleLine1", h.titleLine1());
                putIfPresent(out, "titleLine2", h.titleLine2());
                putIfPresent(out, "body", h.body());
                putIfPresent(out, "ctaLabel", h.ctaLabel());
                putIfPresent(out, "ctaLink", h.ctaLink());
            }
        }
        return out;
    }

    /** 公告文字必填、不超过 {@link #MAX_ANNOUNCEMENT_TEXT} 字、不含换行等控制字符；链接可选，规则同 banner 链接。 */
    public static Announcement announcement(Map<String, Object> c) {
        String text = text(c.get("text"));
        if (text == null
                || text.codePointCount(0, text.length()) > MAX_ANNOUNCEMENT_TEXT
                || text.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f)) {
            throw invalid(MessageText.variant(
                    SearchError.CMS_FLOOR_CONTENT_INVALID, "announcementText", MAX_ANNOUNCEMENT_TEXT));
        }
        String link = text(c.get("link"));
        if (link != null && !safeUrl(link)) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "announcementLink"));
        }
        return new Announcement(text, link);
    }

    /**
     * 首屏文案：标题第一行必填；各段都是一行纯文本、有长度上限（上限按版面定，超了会折成多行或挤掉按钮）；
     * 按钮链接可选，规则同 banner 链接。
     */
    public static Hero hero(Map<String, Object> c) {
        String title1 = heroLine(c, "titleLine1", MAX_HERO_TITLE);
        if (title1 == null) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "heroTitle", MAX_HERO_TITLE));
        }
        String link = text(c.get("ctaLink"));
        if (link != null && !safeUrl(link)) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "heroLink"));
        }
        return new Hero(
                heroLine(c, "eyebrow", MAX_HERO_EYEBROW),
                title1,
                heroLine(c, "titleLine2", MAX_HERO_TITLE),
                heroLine(c, "body", MAX_HERO_BODY),
                heroLine(c, "ctaLabel", MAX_HERO_CTA),
                link);
    }

    private static String heroLine(Map<String, Object> c, String key, int max) {
        String v = text(c.get(key));
        if (v != null && (v.codePointCount(0, v.length()) > max || v.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f))) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "heroText", key, max));
        }
        return v;
    }

    private static void putIfPresent(Map<String, Object> out, String key, String value) {
        if (value != null) {
            out.put(key, value);
        }
    }

    public static List<Banner> banners(Map<String, Object> c) {
        List<?> items = list(c.get("items"));
        if (items.isEmpty() || items.size() > MAX_BANNERS) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "bannerCount", MAX_BANNERS));
        }
        List<Banner> out = new ArrayList<>();
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> m)) {
                throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "bannerItem"));
            }
            String image = text(m.get("image"));
            String alt = text(m.get("alt"));
            String link = text(m.get("link"));
            if (image == null || !safeUrl(image)) {
                throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "bannerImage"));
            }
            if (alt == null || alt.length() > 200) {
                throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "bannerAlt"));
            }
            if (link != null && !safeUrl(link)) {
                throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "bannerLink"));
            }
            out.add(new Banner(image, alt, link));
        }
        return out;
    }

    public static List<Long> categoryIds(Map<String, Object> c) {
        List<Long> ids = ids(c.get("categoryIds"));
        if (ids.isEmpty() || ids.size() > MAX_CATEGORIES) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "categoryCount", MAX_CATEGORIES));
        }
        return ids;
    }

    public static ProductList productList(Map<String, Object> c) {
        Object rawIds = c.get("productIds");
        if (rawIds != null && !list(rawIds).isEmpty()) {
            List<Long> ids = ids(rawIds);
            if (ids.size() > MAX_PRODUCTS) {
                throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "productCount", MAX_PRODUCTS));
            }
            return new ProductList(ids, null, null, SortType.RELEVANCE, ids.size());
        }
        if (!(c.get("query") instanceof Map<?, ?> q)) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "productSource"));
        }
        String keyword = text(q.get("keyword"));
        Long categoryId = q.get("categoryId") == null ? null : id(q.get("categoryId"));
        if (keyword == null && categoryId == null) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "queryCriteria"));
        }
        SortType sort;
        try {
            sort = q.get("sort") == null ? SortType.RELEVANCE : SortType.valueOf(String.valueOf(q.get("sort")));
        } catch (IllegalArgumentException e) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "unknownSort"));
        }
        int limit = c.get("limit") == null ? DEFAULT_LIMIT : (int) id(c.get("limit"));
        if (limit < 1 || limit > MAX_PRODUCTS) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "limit", MAX_PRODUCTS));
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
                throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "idPositive"));
            }
            return id;
        } catch (NumberFormatException e) {
            throw invalid(MessageText.variant(SearchError.CMS_FLOOR_CONTENT_INVALID, "invalidId", String.valueOf(v)));
        }
    }

    private static String text(Object o) {
        if (o == null) {
            return null;
        }
        String s = String.valueOf(o).strip();
        return s.isEmpty() ? null : s;
    }

    private static BizException invalid(MessageText detail) {
        return new BizException(SearchError.CMS_FLOOR_CONTENT_INVALID, detail);
    }
}
