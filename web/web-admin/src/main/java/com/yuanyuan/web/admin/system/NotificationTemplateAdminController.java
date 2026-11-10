package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.notification.api.NotificationTemplateApi;
import com.yuanyuan.notification.api.NotificationTemplateApi.EventMappingView;
import com.yuanyuan.notification.api.NotificationTemplateApi.TemplateDetailView;
import com.yuanyuan.notification.api.NotificationTemplateApi.TemplateKey;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * “内容与通知 / 通知模板”（管理后台 #15，变更 iteration-5 #246–#248；权限 notification:template）：模板版本（草稿、预览、发布）与事件映射
 * （启停、渠道）。写操作与审计同一事务；审计不记正文。
 */
@Tag(name = "admin-notification-templates")
@RestController
@RequestMapping("/api/admin/v1/notification")
@RequirePermission(Permissions.NOTIFICATION_TEMPLATE)
class NotificationTemplateAdminController {

    private final NotificationTemplateApi api;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    NotificationTemplateAdminController(NotificationTemplateApi api, AuditApi audit, TransactionTemplate tx) {
        this.api = api;
        this.audit = audit;
        this.tx = tx;
    }

    record NotifyTemplateItem(
            String templateCode,
            String channel,
            String locale,
            String category,
            String subject,
            Integer activeVersion,
            Integer draftVersion,
            Instant updatedAt) {}

    record NotifyTemplateVersion(
            int version, String status, String subject, String body, String updatedBy, Instant updatedAt) {}

    record NotifyTemplateDetail(
            String templateCode,
            String channel,
            String locale,
            String category,
            List<String> variables,
            List<String> requiredVariables,
            List<NotifyTemplateVersion> versions) {
        static NotifyTemplateDetail of(TemplateDetailView v) {
            return new NotifyTemplateDetail(
                    v.templateCode(),
                    v.channel(),
                    v.locale(),
                    v.category(),
                    v.variables(),
                    v.requiredVariables(),
                    v.versions().stream()
                            .map(x -> new NotifyTemplateVersion(
                                    x.version(),
                                    x.status(),
                                    x.subject(),
                                    x.body(),
                                    x.updatedBy() == null ? null : String.valueOf(x.updatedBy()),
                                    x.updatedAt()))
                            .toList());
        }
    }

    record NotifyDraftRequest(String subject, String body, Instant expectedDraftUpdatedAt) {}

    record NotifyPublishRequest(Integer draftVersion, Instant expectedDraftUpdatedAt) {}

    record NotifyPreviewRequest(String subject, String body, Map<String, String> variables) {}

    record NotifyPreview(String subject, String body) {}

    record NotifyMappingItem(
            String id,
            String eventType,
            String recipientRole,
            String templateCode,
            List<String> channels,
            String conditionExpr,
            String filterExpr,
            boolean enabled,
            int version,
            Instant updatedAt,
            boolean required) {
        static NotifyMappingItem of(EventMappingView v) {
            return new NotifyMappingItem(
                    String.valueOf(v.id()),
                    v.eventType(),
                    v.recipientRole(),
                    v.templateCode(),
                    v.channels(),
                    v.conditionExpr(),
                    v.filterExpr(),
                    v.enabled(),
                    v.version(),
                    v.updatedAt(),
                    v.required());
        }
    }

    /** @param filterExpr 空串 = 清除过滤，不传 = 不改 */
    record NotifyMappingUpdate(Boolean enabled, List<String> channels, String filterExpr, Integer version) {}

    @Operation(operationId = "notifyListTemplates", summary = "通知模板列表")
    @GetMapping("/templates")
    List<NotifyTemplateItem> templates() {
        return api.listTemplates().stream()
                .map(v -> new NotifyTemplateItem(
                        v.templateCode(),
                        v.channel(),
                        v.locale(),
                        v.category(),
                        v.subject(),
                        v.activeVersion(),
                        v.draftVersion(),
                        v.updatedAt()))
                .toList();
    }

    @Operation(operationId = "notifyGetTemplate", summary = "模板详情与版本历史")
    @GetMapping("/templates/{code}/{channel}")
    NotifyTemplateDetail template(
            @PathVariable String code,
            @PathVariable String channel,
            @RequestParam(defaultValue = "en-US") String locale) {
        return NotifyTemplateDetail.of(api.getTemplate(new TemplateKey(code, channel, locale)));
    }

    @Operation(operationId = "notifySaveDraft", summary = "保存草稿（变量只能用当前生效版本已有的）")
    @PutMapping("/templates/{code}/{channel}/draft")
    NotifyTemplateDetail saveDraft(
            @PathVariable String code,
            @PathVariable String channel,
            @RequestParam(defaultValue = "en-US") String locale,
            @RequestBody NotifyDraftRequest r,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        TemplateKey key = new TemplateKey(code, channel, locale);
        return tx.execute(s -> {
            TemplateDetailView v = api.saveDraft(new NotificationTemplateApi.SaveTemplateDraftCommand(
                    key, r.subject(), r.body(), r.expectedDraftUpdatedAt(), op));
            record(http, op, "notification:template:draft", "NOTIFICATION_TEMPLATE", code + ":" + channel, Map.of());
            return NotifyTemplateDetail.of(v);
        });
    }

    @Operation(operationId = "notifyPublishTemplate", summary = "发布草稿（原生效版本转为已停用，重投的旧消息仍用当时的版本）")
    @PostMapping("/templates/{code}/{channel}/publish")
    NotifyTemplateDetail publish(
            @PathVariable String code,
            @PathVariable String channel,
            @RequestParam(defaultValue = "en-US") String locale,
            @RequestBody NotifyPublishRequest r,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (r.draftVersion() == null) {
            throw versionRequired();
        }
        TemplateKey key = new TemplateKey(code, channel, locale);
        return tx.execute(s -> {
            TemplateDetailView v = api.publish(new NotificationTemplateApi.PublishTemplateCommand(
                    key, r.draftVersion(), r.expectedDraftUpdatedAt(), op));
            record(
                    http,
                    op,
                    "notification:template:publish",
                    "NOTIFICATION_TEMPLATE",
                    code + ":" + channel,
                    Map.of("version", r.draftVersion()));
            return NotifyTemplateDetail.of(v);
        });
    }

    @Operation(operationId = "notifyPreviewTemplate", summary = "预览（按示例变量渲染，不发送）")
    @PostMapping("/templates/{code}/{channel}/preview")
    NotifyPreview preview(
            @PathVariable String code,
            @PathVariable String channel,
            @RequestParam(defaultValue = "en-US") String locale,
            @RequestBody NotifyPreviewRequest r) {
        NotificationTemplateApi.TemplatePreviewView v =
                api.preview(new TemplateKey(code, channel, locale), r.subject(), r.body(), r.variables());
        return new NotifyPreview(v.subject(), v.body());
    }

    record NotifyCreateLocaleRequest(String sourceLocale, String locale) {}

    @Operation(operationId = "notifyCreateLocale", summary = "新建语言版本（复制来源语言的生效版本为草稿）")
    @PostMapping("/templates/{code}/{channel}/locales")
    NotifyTemplateDetail createLocale(
            @PathVariable String code,
            @PathVariable String channel,
            @RequestBody NotifyCreateLocaleRequest r,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String source = r.sourceLocale() == null ? "en-US" : r.sourceLocale();
        return tx.execute(s -> {
            TemplateDetailView v = api.createLocale(new TemplateKey(code, channel, source), r.locale(), op);
            record(
                    http,
                    op,
                    "notification:template:locale",
                    "NOTIFICATION_TEMPLATE",
                    code + ":" + channel,
                    Map.of("locale", String.valueOf(r.locale())));
            return NotifyTemplateDetail.of(v);
        });
    }

    @Operation(operationId = "notifyListMappings", summary = "事件与模板映射")
    @GetMapping("/mappings")
    List<NotifyMappingItem> mappings() {
        return api.listMappings().stream().map(NotifyMappingItem::of).toList();
    }

    @Operation(operationId = "notifyUpdateMapping", summary = "启停映射、修改渠道（立即生效）")
    @PutMapping("/mappings/{id}")
    NotifyMappingItem updateMapping(
            @PathVariable long id, @RequestBody NotifyMappingUpdate r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (r.version() == null || r.enabled() == null) {
            throw versionRequired();
        }
        return tx.execute(s -> {
            EventMappingView v = api.updateMapping(new NotificationTemplateApi.UpdateEventMappingCommand(
                    id, r.enabled(), r.channels(), r.filterExpr(), r.version(), op));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("eventType", v.eventType());
            detail.put("templateCode", v.templateCode());
            detail.put("enabled", v.enabled());
            detail.put("channels", v.channels());
            detail.put("filterExpr", v.filterExpr());
            record(http, op, "notification:mapping:update", "EVENT_TEMPLATE_MAPPING", String.valueOf(id), detail);
            return NotifyMappingItem.of(v);
        });
    }

    private void record(
            HttpServletRequest http, long op, String action, String type, String target, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                MerchantApi.SELF_SELLER_ID,
                action,
                type,
                target,
                detail,
                null,
                http.getRemoteAddr()));
    }

    private static BizException versionRequired() {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.configVersionRequired"));
    }
}
