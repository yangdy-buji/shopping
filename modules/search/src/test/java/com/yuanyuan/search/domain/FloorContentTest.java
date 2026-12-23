package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.SortType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FloorContentTest {

    @Test
    void normalizesBanners() {
        Map<String, Object> out = FloorContent.normalize(
                FloorType.BANNER,
                Map.of(
                        "items",
                        List.of(Map.of("image", " https://img/x.jpg ", "alt", "Sale", "link", "/c/kitchen-1"))));
        assertThat(out)
                .isEqualTo(Map.of(
                        "items", List.of(Map.of("image", "https://img/x.jpg", "alt", "Sale", "link", "/c/kitchen-1"))));
    }

    @Test
    void rejectsUnsafeOrIncompleteBanners() {
        for (Object item : List.of(
                Map.of("image", "javascript:alert(1)", "alt", "x"),
                Map.of("image", "data:image/png;base64,AA", "alt", "x"),
                Map.of("image", "http://insecure/x.jpg", "alt", "x"),
                Map.of("image", "//evil.example/x.jpg", "alt", "x"),
                Map.of("image", "https://img/x.jpg"),
                Map.of("image", "https://img/x.jpg", "alt", "x", "link", "javascript:void(0)"),
                Map.of("image", "https://img/x.jpg", "alt", "x", "link", "/\\evil"),
                "not-an-object")) {
            assertThatThrownBy(() -> FloorContent.normalize(FloorType.BANNER, Map.of("items", List.of(item))))
                    .as(String.valueOf(item))
                    .isInstanceOf(BizException.class);
        }
        assertThatThrownBy(() -> FloorContent.normalize(FloorType.BANNER, Map.of()))
                .isInstanceOf(BizException.class);
    }

    @Test
    void normalizesCategoryIdsAsStringsAndDeduplicates() {
        assertThat(FloorContent.normalize(FloorType.CATEGORY_ENTRY, Map.of("categoryIds", List.of(3, "3", "4"))))
                .isEqualTo(Map.of("categoryIds", List.of("3", "4")));
        assertThatThrownBy(() -> FloorContent.normalize(FloorType.CATEGORY_ENTRY, Map.of("categoryIds", List.of("x"))))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> FloorContent.normalize(FloorType.CATEGORY_ENTRY, Map.of("categoryIds", List.of(-1))))
                .isInstanceOf(BizException.class);
    }

    @Test
    void productListTakesIdsOrQuery() {
        assertThat(FloorContent.normalize(FloorType.PRODUCT_LIST, Map.of("productIds", List.of("9007199254740993"))))
                .isEqualTo(Map.of("productIds", List.of("9007199254740993")));
        Map<String, Object> q = FloorContent.normalize(
                FloorType.PRODUCT_LIST, Map.of("query", Map.of("keyword", "mug", "categoryId", 5, "sort", "NEWEST")));
        assertThat(q)
                .isEqualTo(Map.of("query", Map.of("keyword", "mug", "categoryId", "5", "sort", "NEWEST"), "limit", 12));
        FloorContent.ProductList pl = FloorContent.productList(q);
        assertThat(pl.sort()).isEqualTo(SortType.NEWEST);
        assertThat(pl.categoryId()).isEqualTo(5L);

        assertThatThrownBy(() -> FloorContent.normalize(FloorType.PRODUCT_LIST, Map.of()))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> FloorContent.normalize(FloorType.PRODUCT_LIST, Map.of("query", Map.of())))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> FloorContent.normalize(
                        FloorType.PRODUCT_LIST, Map.of("query", Map.of("keyword", "a", "sort", "BOGUS"))))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> FloorContent.normalize(
                        FloorType.PRODUCT_LIST, Map.of("query", Map.of("keyword", "a"), "limit", 99)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void clientSideFloorsHaveNoContent() {
        assertThat(FloorContent.normalize(FloorType.RECENTLY_VIEWED, Map.of("x", 1)))
                .isEmpty();
        assertThat(FloorContent.normalize(FloorType.COUPON_ENTRY, null)).isEmpty();
    }

    /** 顶部公告（变更 iteration-5 #1044）：文字必填、一行、不超过 80 字；链接可选，只允许站内路径或 https。 */
    @Test
    void normalizesAnnouncementAndRejectsBadTextOrLink() {
        assertThat(FloorContent.normalize(
                        FloorType.ANNOUNCEMENT, Map.of("text", "  春节期间照常发货  ", "link", "/help/shipping")))
                .containsExactly(Map.entry("text", "春节期间照常发货"), Map.entry("link", "/help/shipping"));
        assertThat(FloorContent.normalize(FloorType.ANNOUNCEMENT, Map.of("text", "x", "link", " ")))
                .containsExactly(Map.entry("text", "x"));
        assertThat(FloorContent.announcement(Map.of("text", "字".repeat(80))).text())
                .hasSize(80);

        for (Map<String, Object> bad : List.<Map<String, Object>>of(
                Map.of(),
                Map.of("text", "  "),
                Map.of("text", "字".repeat(81)),
                Map.of("text", "第一行\n第二行"),
                Map.of("text", "x", "link", "javascript:alert(1)"),
                Map.of("text", "x", "link", "http://example.com"),
                Map.of("text", "x", "link", "//evil.example"))) {
            assertThatThrownBy(() -> FloorContent.normalize(FloorType.ANNOUNCEMENT, bad))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("CMS_FLOOR_CONTENT_INVALID"));
        }
    }

    /** 首屏文案（变更 iteration-5 #1045）：标题第一行必填，各段一行且有长度上限，按钮链接只允许站内路径或 https。 */
    @Test
    void normalizesHeroAndRejectsMissingTitleLongTextOrBadLink() {
        assertThat(FloorContent.normalize(
                        FloorType.HERO,
                        Map.of("titleLine1", " 把日子， ", "titleLine2", "过得更顺手。", "body", " ", "ctaLink", "/c")))
                .containsExactly(
                        Map.entry("titleLine1", "把日子，"), Map.entry("titleLine2", "过得更顺手。"), Map.entry("ctaLink", "/c"));
        FloorContent.Hero full = FloorContent.hero(Map.of(
                "eyebrow",
                "日常好物",
                "titleLine1",
                "一",
                "body",
                "字".repeat(120),
                "ctaLabel",
                "逛逛",
                "ctaLink",
                "https://example.com"));
        assertThat(full.eyebrow()).isEqualTo("日常好物");
        assertThat(full.titleLine2()).isNull();

        for (Map<String, Object> bad : List.<Map<String, Object>>of(
                Map.of(),
                Map.of("titleLine2", "只有第二行"),
                Map.of("titleLine1", "字".repeat(41)),
                Map.of("titleLine1", "x", "eyebrow", "字".repeat(21)),
                Map.of("titleLine1", "x", "body", "字".repeat(121)),
                Map.of("titleLine1", "x", "body", "两\n行"),
                Map.of("titleLine1", "x", "ctaLabel", "字".repeat(21)),
                Map.of("titleLine1", "x", "ctaLink", "javascript:alert(1)"))) {
            assertThatThrownBy(() -> FloorContent.normalize(FloorType.HERO, bad))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("CMS_FLOOR_CONTENT_INVALID"));
        }
    }
}
