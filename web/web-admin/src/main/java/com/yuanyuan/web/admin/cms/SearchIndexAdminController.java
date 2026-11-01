package com.yuanyuan.web.admin.cms;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.search.api.SearchIndexAdminApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 搜索索引运维（系统设置 #16“按任务手动执行”，记审计）：查看状态、触发全量重建、重建单个产品。
 * 设计未给出专门的权限点，按“参数与功能开关”所在的系统设置使用 system:config。
 */
@Tag(name = "admin-search-index")
@RestController
@RequestMapping("/api/admin/v1/search/index")
@RequirePermission(Permissions.SYSTEM_CONFIG)
class SearchIndexAdminController {

    private final SearchIndexAdminApi index;
    private final AuditApi audit;

    SearchIndexAdminController(SearchIndexAdminApi index, AuditApi audit) {
        this.index = index;
        this.audit = audit;
    }

    record IndexStatus(
            boolean available,
            String aliasIndex,
            long documentCount,
            List<String> indices,
            String lastRebuildIndex,
            Instant lastRebuildAt,
            String lastRebuildResult) {}

    record RebuildResponse(String index) {}

    @Operation(summary = "索引状态")
    @GetMapping
    IndexStatus status() {
        SearchIndexAdminApi.IndexStatusView v = index.status();
        return new IndexStatus(
                v.available(),
                v.aliasIndex(),
                v.documentCount(),
                v.indices(),
                v.lastRebuildIndex(),
                v.lastRebuildAt(),
                v.lastRebuildResult());
    }

    @Operation(summary = "触发全量重建（异步；已有重建在进行时 409）")
    @PostMapping("/rebuild")
    @ResponseStatus(HttpStatus.ACCEPTED)
    RebuildResponse rebuild(HttpServletRequest http) {
        String name = index.rebuildIndex();
        record(http, "search:index:rebuild", name);
        return new RebuildResponse(name);
    }

    @Operation(summary = "重建单个产品的索引文档")
    @PostMapping("/products/{productId}/reindex")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reindex(@PathVariable String productId, HttpServletRequest http) {
        long id;
        try {
            id = Long.parseLong(productId);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        index.reindexProduct(id);
        record(http, "search:index:reindex", productId);
    }

    private void record(HttpServletRequest http, String action, String target) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                Auth.admin(http).accountId(),
                1L,
                action,
                "SEARCH_INDEX",
                target,
                Map.of(),
                null,
                http.getRemoteAddr()));
    }
}
