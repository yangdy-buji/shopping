package com.yuanyuan.web.buyer.growth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.growth.api.BioApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * link-in-bio 页数据（平台 SPI 计划 G4；引流页「来源归因 → 2. 短链」）：Instagram / TikTok 主页链接指向买家站 {@code /bio}（也经 {@code go.}
 * 站点的 /bio），条目是追踪短链。公开、CDN 缓存 5 分钟（{@code s-maxage=300}，流量洪峰避坑）；开关 growth.bio 关闭或没有账号时条目为空。
 */
@Tag(name = "buyer-growth-bio")
@RestController
@RequestMapping("/api/buyer/v1/growth/bio")
@PublicEndpoint
class BioController {

    private static final CacheControl PUBLIC_5M =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(300));

    private final BioApi bio;

    BioController(BioApi bio) {
        this.bio = bio;
    }

    /**
     * @param url 追踪短链
     * @param endsAt 下线时间（可空；买家站渲染时再过滤一次）
     */
    record BioEntry(String entryId, String title, String url, String imageUrl, java.time.Instant endsAt) {}

    record BioPageResponse(String handle, String displayName, List<BioEntry> entries) {}

    @Operation(operationId = "growthBioAll", summary = "主页链接页（全部 Instagram / TikTok 账号）")
    @GetMapping
    ResponseEntity<BioPageResponse> all() {
        return page(null);
    }

    @Operation(operationId = "growthBioByHandle", summary = "主页链接页（按账号名，忽略大小写与 @）")
    @GetMapping("/{handle}")
    ResponseEntity<BioPageResponse> byHandle(@PathVariable String handle) {
        // 没有这个账号（或 growth.bio 关着）：404，买家站显示“页面不存在”，不渲染以任意名字为标题的空壳页
        if (!bio.hasPage(handle)) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        return page(handle);
    }

    private ResponseEntity<BioPageResponse> page(String handle) {
        BioApi.BioPage p = bio.entries(handle);
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_5M)
                .body(new BioPageResponse(
                        p.handle(),
                        p.displayName(),
                        p.entries().stream()
                                .map(e -> new BioEntry(
                                        String.valueOf(e.entryId()), e.title(), e.url(), e.imageUrl(), e.endsAt()))
                                .toList()));
    }
}
