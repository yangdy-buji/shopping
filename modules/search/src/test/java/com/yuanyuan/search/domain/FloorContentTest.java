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
}
