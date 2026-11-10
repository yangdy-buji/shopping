package com.yuanyuan.web.buyer.site;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.search.api.SearchError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 帮助中心（买家端 #20，变更 iteration-5 #243）：公开、缓存 60 秒（发布后最迟 60 秒对买家可见）。 */
@Tag(name = "buyer-help")
@RestController
@RequestMapping("/api/buyer/v1")
@PublicEndpoint
class HelpController {

    private static final CacheControl PUBLIC_60S =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(60));

    private final CmsPageApi cms;

    HelpController(CmsPageApi cms) {
        this.cms = cms;
    }

    record HelpArticleSummary(String slug, String title, String category, Instant updatedAt) {}

    record HelpArticle(String slug, String title, String category, String body, int versionNo, Instant effectiveAt) {}

    /** @param body 受限模板，事实值与站点配置由 buyer-web 渲染时插值 */
    record PolicyPageResponse(String slug, String title, String body, int versionNo, Instant effectiveAt) {}

    @Operation(operationId = "policyGetPage", summary = "政策页当前生效版本（取不到时 buyer-web 回退静态内容）")
    @GetMapping("/policies/{slug}")
    ResponseEntity<PolicyPageResponse> policy(@PathVariable String slug) {
        CmsPageApi.PolicyPageView v =
                cms.findPolicyPage(slug).orElseThrow(() -> new BizException(SearchError.CMS_PAGE_NOT_FOUND));
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_60S)
                .body(new PolicyPageResponse(v.slug(), v.title(), v.body(), v.versionNo(), v.effectiveAt()));
    }

    @Operation(operationId = "helpListArticles", summary = "帮助中心目录")
    @GetMapping("/help/articles")
    ResponseEntity<List<HelpArticleSummary>> list() {
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_60S)
                .body(cms.listHelpPages().stream()
                        .map(p -> new HelpArticleSummary(p.slug(), p.title(), p.category(), p.updatedAt()))
                        .toList());
    }

    @Operation(operationId = "helpGetArticle", summary = "帮助文章（当前生效版本）")
    @GetMapping("/help/articles/{slug}")
    ResponseEntity<HelpArticle> get(@PathVariable String slug) {
        CmsPageApi.HelpPageView v =
                cms.findHelpPage(slug).orElseThrow(() -> new BizException(SearchError.CMS_PAGE_NOT_FOUND));
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_60S)
                .body(new HelpArticle(v.slug(), v.title(), v.category(), v.body(), v.versionNo(), v.effectiveAt()));
    }
}
