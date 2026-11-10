package com.yuanyuan.web.admin.cms;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.search.api.CmsPageApi.CmsPageAdminView;
import com.yuanyuan.search.api.CmsPageApi.CmsPageDetailView;
import com.yuanyuan.search.api.CmsPageApi.CmsPageVersionView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * “内容与通知 / 帮助中心”（管理后台 #15，变更 iteration-5 #243–#245；权限 cms:page）：页面列表、草稿、预览、发布（可定时）、下线与恢复。
 * 写操作与审计同一事务；审计只记版本与摘要，不记正文。
 */
@Tag(name = "admin-cms-pages")
@RestController
@RequestMapping("/api/admin/v1/cms/pages")
@RequirePermission(Permissions.CMS_PAGE)
class CmsPageAdminController {

    private final CmsPageApi cms;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    CmsPageAdminController(CmsPageApi cms, AuditApi audit, TransactionTemplate tx) {
        this.cms = cms;
        this.audit = audit;
        this.tx = tx;
    }

    record CmsPageItem(
            String id,
            String slug,
            String type,
            String title,
            String category,
            int sortOrder,
            String status,
            int version,
            Integer liveVersionNo,
            Integer draftVersionNo,
            Instant scheduledAt,
            Instant updatedAt) {
        static CmsPageItem of(CmsPageAdminView v) {
            return new CmsPageItem(
                    String.valueOf(v.id()),
                    v.slug(),
                    v.type(),
                    v.title(),
                    v.category(),
                    v.sortOrder(),
                    v.status(),
                    v.version(),
                    v.liveVersionNo(),
                    v.draftVersionNo(),
                    v.scheduledAt(),
                    v.updatedAt());
        }
    }

    record CmsPageVersionItem(
            int versionNo,
            String title,
            String body,
            String changeSummary,
            boolean materialChange,
            String status,
            Instant effectiveAt,
            String publishedBy,
            Instant publishedAt,
            Instant updatedAt) {
        static CmsPageVersionItem of(CmsPageVersionView v) {
            return new CmsPageVersionItem(
                    v.versionNo(),
                    v.title(),
                    v.body(),
                    v.changeSummary(),
                    v.materialChange(),
                    v.status(),
                    v.effectiveAt(),
                    v.publishedBy() == null ? null : String.valueOf(v.publishedBy()),
                    v.publishedAt(),
                    v.updatedAt());
        }
    }

    record CmsPageDetail(CmsPageItem page, List<CmsPageVersionItem> versions) {
        static CmsPageDetail of(CmsPageDetailView v) {
            return new CmsPageDetail(
                    CmsPageItem.of(v.page()),
                    v.versions().stream().map(CmsPageVersionItem::of).toList());
        }
    }

    record CmsPageCreateRequest(
            String slug, String title, String category, Integer sortOrder, String body, String changeSummary) {}

    record CmsDraftRequest(String title, String body, String changeSummary, Integer version) {}

    record CmsMetaRequest(String category, Integer sortOrder, Integer version) {}

    /**
     * @param effectiveAt 为空 = 立即生效；将来时间 = 定时生效
     * @param materialChange 重大变更（只有政策页可选）：发布后分批邮件告知买家
     */
    record CmsPublishRequest(Instant effectiveAt, Boolean materialChange, Integer version) {}

    record CmsArchiveRequest(Boolean archived, Integer version) {}

    @Operation(operationId = "cmsListPages", summary = "帮助文章与政策页列表（买家当前版本、草稿、定时）")
    @GetMapping
    List<CmsPageItem> list() {
        return cms.listPages().stream().map(CmsPageItem::of).toList();
    }

    @Operation(operationId = "cmsGetPage", summary = "帮助文章或政策页详情与版本历史")
    @GetMapping("/{id}")
    CmsPageDetail get(@PathVariable long id) {
        return CmsPageDetail.of(cms.getPage(id));
    }

    @Operation(operationId = "cmsCreatePage", summary = "新建帮助文章（保存首个草稿）")
    @PostMapping
    CmsPageDetail create(@RequestBody CmsPageCreateRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return audited(
                http,
                op,
                "cms:page:create",
                () -> cms.createPage(new CmsPageApi.CreateCmsPageCommand(
                        r.slug(), r.title(), r.category(), r.sortOrder(), r.body(), r.changeSummary(), op)));
    }

    @Operation(operationId = "cmsSaveDraft", summary = "保存草稿（已发布版本不受影响）")
    @PutMapping("/{id}/draft")
    CmsPageDetail saveDraft(@PathVariable long id, @RequestBody CmsDraftRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return audited(
                http,
                op,
                "cms:page:draft",
                () -> cms.saveDraft(new CmsPageApi.SaveCmsDraftCommand(
                        id, r.title(), r.body(), r.changeSummary(), version(r.version()), op)));
    }

    @Operation(operationId = "cmsUpdatePageMeta", summary = "修改分组与排序（立即生效）")
    @PutMapping("/{id}/meta")
    CmsPageDetail meta(@PathVariable long id, @RequestBody CmsMetaRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return audited(
                http,
                op,
                "cms:page:meta",
                () -> cms.updateMeta(new CmsPageApi.UpdateCmsMetaCommand(
                        id, r.category(), r.sortOrder(), version(r.version()), op)));
    }

    @Operation(operationId = "cmsPublishPage", summary = "发布当前草稿（可定时生效）")
    @PostMapping("/{id}/publish")
    CmsPageDetail publish(@PathVariable long id, @RequestBody CmsPublishRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return audited(
                http,
                op,
                "cms:page:publish",
                () -> cms.publish(new CmsPageApi.PublishCmsPageCommand(
                        id, r.effectiveAt(), Boolean.TRUE.equals(r.materialChange()), version(r.version()), op)));
    }

    @Operation(operationId = "cmsArchivePage", summary = "下线或恢复")
    @PostMapping("/{id}/archive")
    CmsPageDetail archive(@PathVariable long id, @RequestBody CmsArchiveRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        boolean archived = Boolean.TRUE.equals(r.archived());
        return audited(
                http,
                op,
                archived ? "cms:page:archive" : "cms:page:restore",
                () -> cms.setArchived(id, archived, version(r.version()), op));
    }

    private static int version(Integer v) {
        if (v == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.configVersionRequired"));
        }
        return v;
    }

    private CmsPageDetail audited(HttpServletRequest http, long op, String action, Supplier<CmsPageDetailView> call) {
        return tx.execute(s -> {
            CmsPageDetailView v = call.get();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("slug", v.page().slug());
            detail.put("draftVersionNo", v.page().draftVersionNo());
            detail.put("liveVersionNo", v.page().liveVersionNo());
            detail.put("status", v.page().status());
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    op,
                    MerchantApi.SELF_SELLER_ID,
                    action,
                    "CMS_PAGE",
                    String.valueOf(v.page().id()),
                    detail,
                    null,
                    http.getRemoteAddr()));
            return CmsPageDetail.of(v);
        });
    }
}
