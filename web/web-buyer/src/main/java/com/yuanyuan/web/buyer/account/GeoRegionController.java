package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.user.api.GeoRegionApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行政区划（中国站设计 §5.5，变更 cn-#6、cn-#24）：地址表单省 / 市 / 区三级联动。公开、缓存 1 小时（区划一年调整一次），不下发 XSRF Cookie
 * （common CsrfFilter.PUBLIC_GEO_PREFIX）。美国站没有数据，返回空列表。
 */
@Tag(name = "buyer-geo")
@RestController
@RequestMapping("/api/buyer/v1/geo")
@PublicEndpoint
class GeoRegionController {

    private static final CacheControl PUBLIC_1H =
            CacheControl.maxAge(Duration.ofHours(1)).cachePublic().sMaxAge(Duration.ofHours(1));

    private final GeoRegionApi geo;

    GeoRegionController(GeoRegionApi geo) {
        this.geo = geo;
    }

    /** @param leaf 没有下级：可作为地址的 regionCode */
    record GeoRegion(String code, String name, int level, boolean leaf) {}

    @Operation(summary = "下级行政区划（parent 为空取省级）")
    @GetMapping("/regions")
    ResponseEntity<List<GeoRegion>> regions(@RequestParam(required = false) String parent) {
        String p = parent == null || parent.isBlank() ? null : parent.strip();
        if (p != null && !p.matches("\\d{6}")) {
            return ResponseEntity.ok().cacheControl(PUBLIC_1H).body(List.of());
        }
        List<GeoRegion> body = geo.children(p).stream()
                .map(r -> new GeoRegion(r.code(), r.name(), r.level(), r.leaf()))
                .toList();
        return ResponseEntity.ok().cacheControl(PUBLIC_1H).body(body);
    }
}
