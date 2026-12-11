package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 导入用到的后台类目：按名字复用叶子类目，没有就建在根「B2B 贸易」下；规格表导入共用。 */
final class BackendCategories {

    static final String B2B_ROOT = "B2B 贸易";

    private BackendCategories() {}

    /**
     * 现有同名叶子类目优先复用；没有就在根「B2B 贸易」（没有则先建）下建叶子，无合规标记。须在事务内。规格表导入共用。
     */
    static long ensureLeaf(
            CatalogAdminApi catalog,
            ImportItemRepository items,
            String name,
            int sort,
            LocalDateTime now,
            boolean[] created) {
        // 后台类目名没有唯一键：先锁住哨兵行（事务内第一件事），把“查树再建”串行化，并发的两次导入只会建一份根与叶子
        items.lockCategoryTree(now);
        List<CategoryNode> tree = catalog.getCategoryTree();
        Optional<CategoryNode> reuse = find(tree, leafNamed(name));
        if (reuse.isPresent()) {
            return reuse.get().categoryId();
        }
        long root = tree.stream()
                .filter(n -> n.parentId() == 0 && B2B_ROOT.equals(n.name()))
                .findFirst()
                .map(CategoryNode::categoryId)
                .orElseGet(() -> catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                        null, 0, B2B_ROOT, 0, null, null, null, List.of(), null, null)));
        long leaf = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, root, name.strip(), sort, null, null, null, List.of(), null, null));
        created[0] = true;
        return leaf;
    }

    /** 后台有没有这个名字的叶子类目（预演时提示“将新建”）。 */
    static boolean leafExists(CatalogAdminApi catalog, String name) {
        return find(catalog.getCategoryTree(), leafNamed(name)).isPresent();
    }

    private static java.util.function.Predicate<CategoryNode> leafNamed(String name) {
        return n -> n.leaf() && n.name().equalsIgnoreCase(name.strip());
    }

    private static Optional<CategoryNode> find(List<CategoryNode> nodes, java.util.function.Predicate<CategoryNode> p) {
        for (CategoryNode n : nodes) {
            if (p.test(n)) {
                return Optional.of(n);
            }
            Optional<CategoryNode> inner = find(n.children() == null ? List.of() : n.children(), p);
            if (inner.isPresent()) {
                return inner;
            }
        }
        return Optional.empty();
    }
}
