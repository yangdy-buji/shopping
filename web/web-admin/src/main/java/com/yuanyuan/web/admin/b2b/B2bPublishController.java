package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.SitePublishApi;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bPublishRequested;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bPublishRun;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bPublishStatus;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bRollbackRequest;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** B2B 站点发布（页面「B2B → 站点发布」）。权限 b2b:publish；发布与回滚只登记请求，由 worker 执行。 */
@Tag(name = "admin-b2b-publish")
@RestController
@RequestMapping("/api/admin/v1/b2b/publish")
@RequirePermission(Permissions.B2B_PUBLISH)
class B2bPublishController {

    private final SitePublishApi publish;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bPublishController(SitePublishApi publish, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.publish = publish;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bPublishSite", summary = "发布站点快照（已在排队或构建中 409 B2B_PUBLISH_RUNNING；未启用或没配好 503）")
    @PostMapping
    B2bPublishRequested request(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op, "b2b.admin.site-publish", idempotencyKey, Map.of(), B2bPublishRequested.class, () -> {
                    long id = support.audited(
                            http, "b2b:site-publish", "b2b_publish_run", r -> r, Map.of(), () -> publish.request(op));
                    return new B2bPublishRequested(String.valueOf(id));
                });
    }

    @Operation(operationId = "b2bRollbackSite", summary = "回到曾经上线过的快照版本（之后的内容修改会自动发出库里的最新内容）")
    @PostMapping("/rollback")
    B2bPublishRequested rollback(
            @Valid @RequestBody B2bRollbackRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op, "b2b.admin.site-rollback", idempotencyKey, req, B2bPublishRequested.class, () -> {
                    long id = support.audited(
                            http,
                            "b2b:site-rollback",
                            "b2b_publish_run",
                            r -> r,
                            Map.of("catalogVersion", req.catalogVersion()),
                            () -> publish.rollback(req.catalogVersion(), op));
                    return new B2bPublishRequested(String.valueOf(id));
                });
    }

    @Operation(operationId = "b2bPublishStatus", summary = "站点发布状态（开关、配置、待发布、进行中的发布、线上版本、是否停在回滚版本）")
    @GetMapping("/status")
    B2bPublishStatus status() {
        return B2bPublishStatus.of(publish.status());
    }

    @Operation(operationId = "b2bPublishRuns", summary = "发布记录（新到旧）")
    @GetMapping("/runs")
    PageResult<B2bPublishRun> runs(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return publish.runs(new PageQuery(page, size)).map(B2bPublishRun::of);
    }
}
