package com.yuanyuan.web.admin.listing;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.ListingSkillPackApi.SkillFile;
import com.yuanyuan.product.api.ListingSkillReleaseAdminApi;
import com.yuanyuan.product.api.ListingSkillReleaseAdminApi.ReleaseView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统设置 / 发品技能包（权限 listing:skill:release，敏感；管理后台 #16）：暂存、双人复核后发布、废弃旧版，查看下载量与各来源首次提交通过率。写操作记审计。
 */
@Tag(name = "admin-skill-release")
@RestController
@RequestMapping("/api/admin/v1/listing/skill-releases")
class ListingSkillReleaseAdminController {

    private static final Duration PASS_RATE_WINDOW = Duration.ofDays(30);

    private final ListingSkillReleaseAdminApi releases;
    private final AuditApi audit;
    private final Clock clock;

    ListingSkillReleaseAdminController(ListingSkillReleaseAdminApi releases, AuditApi audit, Clock clock) {
        this.releases = releases;
        this.audit = audit;
        this.clock = clock;
    }

    record SkillReleaseItem(
            String version,
            int major,
            String specVersion,
            String archiveSha256,
            String baseUrl,
            String changelog,
            String status,
            String publishedBy,
            String approvedBy,
            String rejectedBy,
            String rejectNote,
            String deprecatedBy,
            Instant publishedAt,
            Instant deprecatedAt,
            long downloadCount,
            Instant createdAt) {}

    record SkillReleaseFileItem(String path, long size, String sha256) {}

    record SkillReleasePassRate(String clientType, long firstSubmissions, long passed) {}

    record SkillReleaseOverview(
            String buildVersion,
            String servedVersion,
            String configuredBaseUrl,
            int passRateDays,
            List<SkillReleasePassRate> passRates) {}

    record SkillReleaseStageRequest(String baseUrl) {}

    record SkillReleaseApproveRequest(String archiveSha256) {}

    record SkillReleaseRejectRequest(String note) {}

    @Operation(operationId = "adminSkillReleasesOverview", summary = "技能包总览：代码版本、线上版本、各来源首次提交通过率（近 30 天）")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @GetMapping("/overview")
    SkillReleaseOverview overview() {
        var o = releases.overview(clock.instant().minus(PASS_RATE_WINDOW));
        return new SkillReleaseOverview(
                o.buildVersion(),
                o.servedVersion(),
                o.configuredBaseUrl(),
                (int) PASS_RATE_WINDOW.toDays(),
                o.passRates().stream()
                        .map(r -> new SkillReleasePassRate(r.clientType(), r.firstSubmissions(), r.passed()))
                        .toList());
    }

    @Operation(operationId = "adminSkillReleasesList", summary = "发布记录（版本从高到低）")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @GetMapping
    List<SkillReleaseItem> list() {
        return releases.list().stream()
                .map(ListingSkillReleaseAdminController::item)
                .toList();
    }

    @Operation(operationId = "adminSkillReleasesFiles", summary = "快照内的文件清单（复核用）")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @GetMapping("/{version}/files")
    List<SkillReleaseFileItem> files(@PathVariable String version) {
        return releases.files(version).stream()
                .map(f -> new SkillReleaseFileItem(f.path(), f.size(), f.sha256()))
                .toList();
    }

    @Operation(operationId = "adminSkillReleasesArchive", summary = "下载快照 zip（含未发布的，复核用）")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @GetMapping(value = "/{version}/archive", produces = "application/zip")
    ResponseEntity<byte[]> archive(@PathVariable String version) {
        SkillFile f = releases.archive(version);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .header("Content-Disposition", "attachment; filename=\"listing-skill.zip\"")
                .body(f.content());
    }

    @Operation(operationId = "adminSkillReleasesStage", summary = "暂存当前代码版本并发起发布（操作人即发布人）")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @PostMapping
    SkillReleaseItem stage(@RequestBody(required = false) SkillReleaseStageRequest req, HttpServletRequest http) {
        long staff = Auth.admin(http).accountId();
        ReleaseView v = releases.stage(staff, req == null ? null : req.baseUrl());
        audit(http, staff, "listing:skill:stage", v);
        return item(v);
    }

    @Operation(operationId = "adminSkillReleasesApprove", summary = "复核通过并发布（复核人须不同于发布人）")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @PostMapping("/{version}/approve")
    SkillReleaseItem approve(
            @PathVariable String version, @RequestBody SkillReleaseApproveRequest req, HttpServletRequest http) {
        long staff = Auth.admin(http).accountId();
        ReleaseView v = releases.approve(version, staff, req.archiveSha256());
        audit(http, staff, "listing:skill:publish", v);
        return item(v);
    }

    @Operation(operationId = "adminSkillReleasesReject", summary = "复核驳回")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @PostMapping("/{version}/reject")
    SkillReleaseItem reject(
            @PathVariable String version, @RequestBody SkillReleaseRejectRequest req, HttpServletRequest http) {
        long staff = Auth.admin(http).accountId();
        ReleaseView v = releases.reject(version, staff, req.note());
        audit(http, staff, "listing:skill:reject", v);
        return item(v);
    }

    @Operation(operationId = "adminSkillReleasesDeprecate", summary = "废弃：别名与发现文件不再推荐，固定版本目录仍可下载")
    @RequirePermission(Permissions.LISTING_SKILL_RELEASE)
    @PostMapping("/{version}/deprecate")
    SkillReleaseItem deprecate(@PathVariable String version, HttpServletRequest http) {
        long staff = Auth.admin(http).accountId();
        ReleaseView v = releases.deprecate(version, staff);
        audit(http, staff, "listing:skill:deprecate", v);
        return item(v);
    }

    private void audit(HttpServletRequest http, long staff, String action, ReleaseView v) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                staff,
                MerchantApi.SELF_SELLER_ID,
                action,
                "LISTING_SKILL_RELEASE",
                v.version(),
                Map.of("sha256", v.archiveSha256(), "status", v.status()),
                null,
                http.getRemoteAddr()));
    }

    private static String str(Long id) {
        return id == null ? null : String.valueOf(id);
    }

    private static SkillReleaseItem item(ReleaseView v) {
        return new SkillReleaseItem(
                v.version(),
                v.major(),
                v.specVersion(),
                v.archiveSha256(),
                v.baseUrl(),
                v.changelog(),
                v.status(),
                str(v.publishedBy()),
                str(v.approvedBy()),
                str(v.rejectedBy()),
                v.rejectNote(),
                str(v.deprecatedBy()),
                v.publishedAt(),
                v.deprecatedAt(),
                v.downloadCount(),
                v.createdAt());
    }
}
