package com.yuanyuan.search.application;

import com.yuanyuan.search.api.SearchApi.CategoryNodeView;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 前台类目树（不可变快照）：前台类目展开为后台类目作为过滤条件；按产品的后台类目路径反推它所属的前台类目（分面）。
 * 父节点缺失的节点视为一级类目。
 */
public final class CategoryTree {

    private final Map<Long, FrontendCategory> byId = new HashMap<>();
    private final Map<Long, List<FrontendCategory>> children = new HashMap<>();
    private final List<FrontendCategory> roots = new ArrayList<>();

    public CategoryTree(Collection<FrontendCategory> nodes) {
        Comparator<FrontendCategory> order =
                Comparator.comparingInt(FrontendCategory::sort).thenComparingLong(FrontendCategory::id);
        for (FrontendCategory n : nodes) {
            byId.put(n.id(), n);
        }
        for (FrontendCategory n : nodes.stream().sorted(order).toList()) {
            if (n.parentId() == null || !byId.containsKey(n.parentId())) {
                roots.add(n);
            } else {
                children.computeIfAbsent(n.parentId(), k -> new ArrayList<>()).add(n);
            }
        }
    }

    public static CategoryTree empty() {
        return new CategoryTree(List.of());
    }

    public Optional<FrontendCategory> find(long id) {
        return Optional.ofNullable(byId.get(id));
    }

    public List<FrontendCategory> childrenOf(Long id) {
        return id == null ? List.copyOf(roots) : List.copyOf(children.getOrDefault(id, List.of()));
    }

    /** 该前台类目及其全部子孙映射到的后台类目；不存在时为空集合。 */
    public Set<Long> backendCategoryIds(long frontendId) {
        Set<Long> out = new LinkedHashSet<>();
        collect(byId.get(frontendId), out, new HashSet<>());
        return out;
    }

    private void collect(FrontendCategory node, Set<Long> out, Set<Long> seen) {
        if (node == null || !seen.add(node.id())) {
            return;
        }
        if (node.backendCategoryIds() != null) {
            out.addAll(node.backendCategoryIds());
        }
        for (FrontendCategory c : children.getOrDefault(node.id(), List.of())) {
            collect(c, out, seen);
        }
    }

    /** 产品所属的前台类目：映射命中其后台类目路径的节点及这些节点的祖先。 */
    public List<Long> frontendIdsFor(Collection<Long> categoryPath) {
        if (categoryPath == null || categoryPath.isEmpty()) {
            return List.of();
        }
        Set<Long> path = new HashSet<>(categoryPath);
        Set<Long> out = new LinkedHashSet<>();
        for (FrontendCategory n : byId.values()) {
            if (n.backendCategoryIds() != null
                    && n.backendCategoryIds().stream().anyMatch(path::contains)) {
                FrontendCategory cur = n;
                Set<Long> seen = new HashSet<>();
                while (cur != null && seen.add(cur.id())) {
                    out.add(cur.id());
                    cur = cur.parentId() == null ? null : byId.get(cur.parentId());
                }
            }
        }
        return out.stream().sorted().toList();
    }

    /**
     * 详情页面包屑：直接绑定该后台类目的前台类目里最深的一个，自根到该节点；没有绑定时为空（变更 iteration-5 #810）。
     * 同深度取排序靠前、id 小的。
     */
    public List<FrontendCategory> trailFor(long backendCategoryId) {
        List<FrontendCategory> best = List.of();
        for (FrontendCategory n : byId.values().stream()
                .sorted(Comparator.comparingInt(FrontendCategory::sort).thenComparingLong(FrontendCategory::id))
                .toList()) {
            if (n.backendCategoryIds() == null || !n.backendCategoryIds().contains(backendCategoryId)) {
                continue;
            }
            List<FrontendCategory> trail = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            FrontendCategory cur = n;
            while (cur != null && seen.add(cur.id())) {
                trail.addFirst(cur);
                cur = cur.parentId() == null ? null : byId.get(cur.parentId());
            }
            if (trail.size() > best.size()) {
                best = trail;
            }
        }
        return List.copyOf(best);
    }

    public List<CategoryNodeView> toViews() {
        return views(roots, new HashSet<>());
    }

    private List<CategoryNodeView> views(List<FrontendCategory> nodes, Set<Long> seen) {
        List<CategoryNodeView> out = new ArrayList<>();
        for (FrontendCategory n : nodes) {
            if (!seen.add(n.id())) {
                continue;
            }
            out.add(new CategoryNodeView(
                    n.id(),
                    n.parentId(),
                    n.name(),
                    n.slug(),
                    n.image(),
                    views(children.getOrDefault(n.id(), List.of()), seen)));
        }
        return out;
    }
}
