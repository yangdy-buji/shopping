package com.yuanyuan.selection.application;

import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 平台类目树的索引（一次流水线运行取一次 {@code CatalogAdminApi.getCategoryTree()}）：叶子的名称路径、祖先、受限类型与合规标记（沿祖先继承）。
 * 停用的类目及其子类目不进索引（AI 映射到它们时当作未映射）。
 */
final class CategoryIndex {

    /**
     * @param path 名称路径（「Home > Kitchen > Gadgets」）
     * @param ancestors 自己与全部祖先的 id
     * @param restrictedType 自己或祖先的受限类型（AGE / FOOD / PERISHABLE；没有为空）
     * @param flags 自己与祖先的合规标记并集
     */
    record Info(long id, String path, Set<Long> ancestors, String restrictedType, Set<String> flags) {}

    private final Map<Long, Info> leaves = new LinkedHashMap<>();

    CategoryIndex(List<CategoryNode> roots) {
        for (CategoryNode n : roots) {
            walk(n, List.of(), Set.of(), null, Set.of());
        }
    }

    static CategoryIndex empty() {
        return new CategoryIndex(List.of());
    }

    private void walk(CategoryNode n, List<String> names, Set<Long> ancestors, String restricted, Set<String> flags) {
        if ("DISABLED".equalsIgnoreCase(n.status())) {
            return;
        }
        List<String> path = new ArrayList<>(names);
        path.add(n.name());
        Set<Long> anc = new LinkedHashSet<>(ancestors);
        anc.add(n.categoryId());
        String r = n.restrictedType() != null ? n.restrictedType().name() : restricted;
        Set<String> f = new LinkedHashSet<>(flags);
        if (n.complianceFlags() != null) {
            f.addAll(n.complianceFlags());
        }
        if (n.leaf() || n.children() == null || n.children().isEmpty()) {
            leaves.put(
                    n.categoryId(),
                    new Info(n.categoryId(), String.join(" > ", path), Set.copyOf(anc), r, Set.copyOf(f)));
            return;
        }
        for (CategoryNode c : n.children()) {
            walk(c, path, anc, r, f);
        }
    }

    Optional<Info> leaf(Long id) {
        return id == null ? Optional.empty() : Optional.ofNullable(leaves.get(id));
    }

    /** 给 AI 的类目清单（id|路径，每行一个，按 id）。 */
    String promptList() {
        StringBuilder sb = new StringBuilder();
        leaves.values().stream()
                .sorted(java.util.Comparator.comparingLong(Info::id))
                .forEach(i -> sb.append(i.id()).append('|').append(i.path()).append('\n'));
        return sb.toString().strip();
    }

    /** 类目或其祖先在集合里（「含子类目」）。 */
    boolean within(Long id, Set<Long> roots) {
        return leaf(id).map(i -> i.ancestors().stream().anyMatch(roots::contains))
                .orElse(false);
    }

    int size() {
        return leaves.size();
    }
}
