package com.yuanyuan.user.api;

import java.util.List;
import java.util.Optional;

/**
 * 中国行政区划（中国站设计 §5.5，变更 cn-#6、cn-#24）：买家地址表单省 / 市 / 区三级联动与地址校验共用 geo_region。美国站不使用（表可为空）。
 * 调用方：web-buyer（{@code GET /api/buyer/v1/geo/regions?parent=}）。
 */
public interface GeoRegionApi {

    /** 启用的下级区划，按 sort_order、代码排序；parentCode 为空取省级。 */
    List<RegionView> children(String parentCode);

    /** 按代码取从省到该级的名称；代码不存在返回空（停用的照常返回，老地址仍可展示）。 */
    Optional<RegionPath> path(String code);

    /**
     * @param leaf 没有启用的下级（可作为下单地址的区划代码）
     */
    record RegionView(String code, String name, int level, boolean leaf) {}

    /**
     * 从省到该级的名称。直辖市与不设区的地级市少一级时：直辖市的 city 取省级名称；不设区的地级市 district 为空。
     *
     * @param leaf 没有启用的下级
     * @param enabled 该区划未停用
     */
    record RegionPath(String code, String province, String city, String district, boolean leaf, boolean enabled) {}
}
