package com.yuanyuan.product.application.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeRow;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 搜索回查批量取属性、品牌型号匹配按游标扫完（全局 review，变更 iteration-5 #856）。 */
class IndexBatchLookupTest {

    static ProductRow product(long id, long categoryId, String model) {
        ProductRow p = new ProductRow();
        p.id = id;
        p.categoryId = categoryId;
        p.modelNumber = model;
        return p;
    }

    static ProductAttributeValueRow value(long id, long productId, long attrId, Long valueId, String text) {
        ProductAttributeValueRow r = new ProductAttributeValueRow();
        r.id = id;
        r.productId = productId;
        r.attributeId = attrId;
        r.valueId = valueId;
        r.textValue = text;
        return r;
    }

    static AttributeRow attr(long id, String name) {
        AttributeRow a = new AttributeRow();
        a.id = id;
        a.code = "a" + id;
        a.name = name;
        return a;
    }

    static CategoryAttributeRow template(long attrId, int sort, boolean searchable) {
        CategoryAttributeRow t = new CategoryAttributeRow();
        t.attributeId = attrId;
        t.sort = sort;
        t.searchable = searchable;
        return t;
    }

    @Test
    @SuppressWarnings("unchecked")
    void batchAttrsEqualPerProductResultsWithOneQueryPerKind() {
        ProductAttributeValueMapper values = mock(ProductAttributeValueMapper.class);
        CategoryService catalog = mock(CategoryService.class);
        ProductRow p1 = product(1, 10, "K1");
        ProductRow p2 = product(2, 20, "K2");
        List<ProductAttributeValueRow> all = List.of(
                value(1, 1, 100, 1000L, null),
                value(2, 1, 200, null, "steel"),
                value(3, 2, 100, 1001L, null),
                value(4, 2, 300, null, "hidden"));
        when(values.selectList(any(Wrapper.class)))
                .thenReturn(all)
                .thenReturn(all.subList(0, 2))
                .thenReturn(all.subList(0, 2))
                .thenReturn(all.subList(2, 4))
                .thenReturn(all.subList(2, 4));
        when(catalog.attributesById(anyCollection()))
                .thenReturn(Map.of(100L, attr(100, "Color"), 200L, attr(200, "Material"), 300L, attr(300, "Note")));
        when(catalog.valueNames(anyCollection())).thenReturn(Map.of(100L, Map.of(1000L, "Black", 1001L, "White")));
        when(catalog.templateOf(10L)).thenReturn(Map.of(100L, template(100, 2, true), 200L, template(200, 1, true)));
        when(catalog.templateOf(20L)).thenReturn(Map.of(100L, template(100, 1, true), 300L, template(300, 2, false)));
        ProductAttributeViews views = new ProductAttributeViews(values, catalog);

        Map<Long, ProductLibraryService.IndexAttrs> batch = views.indexAttrs(List.of(p1, p2));
        verify(values, times(1)).selectList(any(Wrapper.class));
        verify(catalog, times(1)).attributesById(anyCollection());

        for (ProductRow p : List.of(p1, p2)) {
            assertThat(batch.get(p.id).displays()).isEqualTo(views.attrDisplays(p));
            assertThat(batch.get(p.id).searchable()).isEqualTo(views.searchableAttrValues(p));
        }
        assertThat(batch.get(1L).searchable()).extracting(v -> v.value()).containsExactly("steel", "Black");
        assertThat(batch.get(2L).searchable()).extracting(v -> v.value()).containsExactly("White");
    }

    @Test
    void modelScanPagesUntilAShortPageAndKeepsNormalizedMatches() {
        List<Long> cursors = new ArrayList<>();
        List<ProductRow> hits = ProductLibraryService.scanByModel("ab-12", cursor -> {
            cursors.add(cursor);
            if (cursor == 0) {
                // 第一批满 500 条，命中在最后一条（只取无序前 500 行时会漏掉第二批的命中）
                List<ProductRow> page = new ArrayList<>(LongStream.rangeClosed(1, 499)
                        .mapToObj(i -> product(i, 1, "X" + i))
                        .toList());
                page.add(product(500, 1, "AB 12"));
                return page;
            }
            return List.of(product(501, 1, "ab12"), product(502, 1, "AB-13"));
        });
        assertThat(cursors).containsExactly(0L, 500L);
        assertThat(hits).extracting(p -> p.id).containsExactly(500L, 501L);
        assertThat(ProductLibraryService.scanByModel("Z", cursor -> List.of())).isEmpty();
    }
}
