package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.search.api.SearchApi.CategoryNodeView;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import java.util.List;
import org.junit.jupiter.api.Test;

class CategoryTreeTest {

    final CategoryTree tree = new CategoryTree(List.of(
            new FrontendCategory(2, null, "Home", "home", null, 2, List.of()),
            new FrontendCategory(1, null, "Kitchen", "kitchen", null, 1, List.of(10L)),
            new FrontendCategory(12, 1L, "Cookware", "cookware", null, 2, List.of(12L)),
            new FrontendCategory(11, 1L, "Drinkware", "drinkware", "https://i/d.jpg", 1, List.of(11L, 13L)),
            new FrontendCategory(99, 404L, "Orphan", "orphan", null, 9, null)));

    @Test
    void ordersBySortAndTreatsOrphansAsRoots() {
        List<CategoryNodeView> views = tree.toViews();
        assertThat(views).extracting(CategoryNodeView::name).containsExactly("Kitchen", "Home", "Orphan");
        assertThat(views.getFirst().children())
                .extracting(CategoryNodeView::slug)
                .containsExactly("drinkware", "cookware");
        assertThat(tree.childrenOf(null)).hasSize(3);
        assertThat(tree.childrenOf(1L)).hasSize(2);
    }

    @Test
    void expandsFrontendCategoryToBackendIncludingDescendants() {
        assertThat(tree.backendCategoryIds(1)).containsExactlyInAnyOrder(10L, 11L, 12L, 13L);
        assertThat(tree.backendCategoryIds(11)).containsExactlyInAnyOrder(11L, 13L);
        assertThat(tree.backendCategoryIds(2)).isEmpty();
        assertThat(tree.backendCategoryIds(404)).isEmpty();
        assertThat(tree.find(404)).isEmpty();
    }

    @Test
    void derivesFrontendCategoriesWithAncestorsFromBackendPath() {
        assertThat(tree.frontendIdsFor(List.of(5L, 13L))).containsExactly(1L, 11L);
        assertThat(tree.frontendIdsFor(List.of(10L))).containsExactly(1L);
        assertThat(tree.frontendIdsFor(List.of())).isEmpty();
        assertThat(tree.frontendIdsFor(null)).isEmpty();
        assertThat(CategoryTree.empty().toViews()).isEmpty();
    }

    /** 详情页面包屑：绑定该后台类目的最深前台类目，自根到该节点（变更 iteration-5 #810）。 */
    @Test
    void trailRunsFromRootToTheDeepestBoundNode() {
        assertThat(tree.trailFor(13L)).extracting(FrontendCategory::name).containsExactly("Kitchen", "Drinkware");
        assertThat(tree.trailFor(10L)).extracting(FrontendCategory::name).containsExactly("Kitchen");
        assertThat(tree.trailFor(777L)).isEmpty();
        // 同一后台类目绑在一级与二级时取更深的
        CategoryTree both = new CategoryTree(List.of(
                new FrontendCategory(1, null, "Kitchen", "kitchen", null, 1, List.of(13L)),
                new FrontendCategory(11, 1L, "Drinkware", "drinkware", null, 1, List.of(13L))));
        assertThat(both.trailFor(13L)).extracting(FrontendCategory::id).containsExactly(1L, 11L);
    }
}
