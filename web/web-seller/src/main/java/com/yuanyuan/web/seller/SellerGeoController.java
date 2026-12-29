package com.yuanyuan.web.seller;

import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.user.api.GeoRegionApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行政区划：中国站填地址选省市区用。区划是公开资料，登录员工都可读；美国站没有数据，返回空列表。
 */
@Tag(name = "seller-geo")
@RestController
@RequestMapping("/api/seller/v1/geo")
class SellerGeoController {

    private final GeoRegionApi geo;

    SellerGeoController(GeoRegionApi geo) {
        this.geo = geo;
    }

    /** @param leaf 没有下级：可作为地址的 regionCode */
    record SellerGeoRegionJson(String code, String name, int level, boolean leaf) {}

    @Operation(operationId = "sellerGeoRegions", summary = "下级行政区划（parent 为空取省级）")
    @StaffOnly
    @GetMapping("/regions")
    List<SellerGeoRegionJson> regions(@RequestParam(required = false) String parent) {
        String p = parent == null || parent.isBlank() ? null : parent.strip();
        if (p != null && !p.matches("\\d{6}")) {
            return List.of();
        }
        return geo.children(p).stream()
                .map(r -> new SellerGeoRegionJson(r.code(), r.name(), r.level(), r.leaf()))
                .toList();
    }
}
