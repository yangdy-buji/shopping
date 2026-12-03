package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.infrastructure.GeoRegionMapper;
import com.yuanyuan.user.infrastructure.GeoRegionRow;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/** {@link GeoRegionApi} 的实现：直接读 geo_region（数据量约三千行、只读，按父级走索引）。 */
@Service
class GeoRegionService implements GeoRegionApi {

    private static final int MAX_DEPTH = 3;

    private final GeoRegionMapper regions;

    GeoRegionService(GeoRegionMapper regions) {
        this.regions = regions;
    }

    @Override
    public List<RegionView> children(String parentCode) {
        QueryWrapper<GeoRegionRow> q = new QueryWrapper<GeoRegionRow>().eq("enabled", 1);
        if (parentCode == null || parentCode.isBlank()) {
            q.eq("level", 1);
        } else {
            q.eq("parent_code", parentCode.strip());
        }
        List<GeoRegionRow> rows = regions.selectList(q.orderByAsc("sort_order").orderByAsc("code"));
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> withChildren = new HashSet<>(
                regions.parentsWithChildren(rows.stream().map(r -> r.code).toList()));
        return rows.stream()
                .map(r -> new RegionView(r.code, r.name, r.level, !withChildren.contains(r.code)))
                .toList();
    }

    @Override
    public Optional<RegionPath> path(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        GeoRegionRow leaf = regions.selectById(code.strip());
        if (leaf == null) {
            return Optional.empty();
        }
        List<GeoRegionRow> chain = new ArrayList<>();
        GeoRegionRow cur = leaf;
        while (cur != null && chain.size() < MAX_DEPTH) {
            chain.addFirst(cur);
            cur = cur.parentCode == null ? null : regions.selectById(cur.parentCode);
        }
        String province = null;
        String city = null;
        String district = null;
        for (GeoRegionRow r : chain) {
            switch (r.level) {
                case 1 -> province = r.name;
                case 2 -> city = r.name;
                default -> district = r.name;
            }
        }
        if (city == null) {
            // 直辖市：区直接挂在省级下
            city = province;
        }
        boolean isLeaf = regions.parentsWithChildren(List.of(leaf.code)).isEmpty();
        return Optional.of(
                new RegionPath(leaf.code, province, city, district, isLeaf, !Boolean.FALSE.equals(leaf.enabled)));
    }
}
