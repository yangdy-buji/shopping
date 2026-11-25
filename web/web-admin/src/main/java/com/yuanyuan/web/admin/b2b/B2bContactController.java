package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.CompanyAdminApi;
import com.yuanyuan.b2b.api.CompanyAdminApi.ContactEdit;
import com.yuanyuan.b2b.api.ContactDiffField;
import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.api.ContactPrivacyApi.AnonymizeResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bContactAck;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bContactAdoptRequest;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bContactCorrectRequest;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bContactEmailRequest;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bContactEmailRevertRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAnonymizeRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAnonymized;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B2B 采购商联系人：更正资料与邮箱、采纳询盘差异（b2b-#37）、匿名化（设计 22-B2B 贸易站 §6.4）。审计只记字段名，不记内容。 */
@Tag(name = "admin-b2b-contact")
@RestController
@RequestMapping("/api/admin/v1/b2b/contacts")
class B2bContactController {

    private static final String TARGET = "b2b_contact";

    private final ContactPrivacyApi privacy;
    private final CompanyAdminApi companies;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bContactController(
            ContactPrivacyApi privacy,
            CompanyAdminApi companies,
            AdminIdempotency idempotency,
            B2bAdminSupport support) {
        this.privacy = privacy;
        this.companies = companies;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(
            operationId = "b2bCorrectContact",
            summary = "更正联系人的姓名、电话、语言（不给的不改；改姓名、电话须有 b2b:contact 并填理由；主管，或有自己负责的、没有别人负责的未关闭商机；审计 b2b:contact:update）")
    @PutMapping("/{contactId}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bContactAck correct(
            @PathVariable String contactId,
            @Valid @RequestBody B2bContactCorrectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        long id = id(contactId);
        boolean contact = req.name() != null || req.phone() != null;
        if (contact) {
            B2bAdminSupport.requirePermission(http, Permissions.B2B_CONTACT);
        }
        String reason = contact ? B2bAdminSupport.reason(req.reason()) : null;
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.contact.update",
                idempotencyKey,
                Map.of("id", contactId, "body", req),
                B2bContactAck.class,
                () -> {
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("version", req.version());
                    Set<String> changed =
                            support.audited(http, "b2b:contact:update", TARGET, x -> id, detail, reason, () -> {
                                Set<String> c = companies.correctContact(
                                        id,
                                        new ContactEdit(req.version(), req.name(), req.phone(), req.language()),
                                        viewer);
                                detail.put("fields", List.copyOf(c));
                                return c;
                            });
                    return new B2bContactAck(contactId, List.copyOf(changed));
                });
    }

    @Operation(
            operationId = "b2bCorrectContactEmail",
            summary = "更正联系人邮箱（须同时有 b2b:opportunity-lead 与 b2b:contact；理由必填，审计 b2b:contact:email）："
                    + "旧邮箱登录的会话与发过的链接立即失效，状态回未验证，给新邮箱发验证链接、给验证过的旧邮箱发通知；新邮箱是别的联系人的 409 B2B_EMAIL_TAKEN")
    @PostMapping("/{contactId}/email")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bContactAck correctEmail(
            @PathVariable String contactId,
            @Valid @RequestBody B2bContactEmailRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bAdminSupport.requirePermission(http, Permissions.B2B_CONTACT);
        B2bViewer viewer = support.viewer(http);
        long id = id(contactId);
        String reason = B2bAdminSupport.reason(req.reason());
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.contact.email",
                idempotencyKey,
                Map.of("id", contactId, "body", req),
                B2bContactAck.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:contact:email",
                            TARGET,
                            x -> id,
                            Map.of("version", req.version(), "fields", List.of("email")),
                            reason,
                            () -> {
                                companies.correctEmail(id, req.version(), req.email(), viewer);
                                return Boolean.TRUE;
                            });
                    return new B2bContactAck(contactId, List.of("email"));
                });
    }

    @Operation(
            operationId = "b2bRevertContactEmail",
            summary = "撤销 7 天内最近一次邮箱更正（须同时有 b2b:opportunity-lead 与 b2b:contact；理由必填，审计 b2b:contact:email-revert）："
                    + "恢复旧邮箱与更正前的状态，新邮箱登录的会话与链接立即失效")
    @PostMapping("/{contactId}/email/revert")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bContactAck revertEmail(
            @PathVariable String contactId,
            @Valid @RequestBody B2bContactEmailRevertRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bAdminSupport.requirePermission(http, Permissions.B2B_CONTACT);
        B2bViewer viewer = support.viewer(http);
        long id = id(contactId);
        String reason = B2bAdminSupport.reason(req.reason());
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.contact.email-revert",
                idempotencyKey,
                Map.of("id", contactId, "body", req),
                B2bContactAck.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:contact:email-revert",
                            TARGET,
                            x -> id,
                            Map.of("version", req.version(), "fields", List.of("email")),
                            reason,
                            () -> {
                                companies.revertEmail(id, req.version(), viewer);
                                return Boolean.TRUE;
                            });
                    return new B2bContactAck(contactId, List.of("email"));
                });
    }

    @Operation(
            operationId = "b2bAdoptContactDiff",
            summary = "把询盘里填的姓名、电话、公司采纳到联系人资料（须有 b2b:contact 与商机权限，理由必填；审计 b2b:contact:adopt）")
    @PostMapping("/{contactId}/adopt-diff")
    @RequirePermission(Permissions.B2B_CONTACT)
    B2bContactAck adopt(
            @PathVariable String contactId,
            @Valid @RequestBody B2bContactAdoptRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        long id = id(contactId);
        String reason = B2bAdminSupport.reason(req.reason());
        Set<ContactDiffField> fields = EnumSet.noneOf(ContactDiffField.class);
        for (String f : req.fields()) {
            fields.add(ContactDiffField.of(f)
                    .orElseThrow(() -> new BizException(
                            CommonError.COMMON_INVALID_ARGUMENT,
                            MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "b2b.field", "fields"),
                            Map.of("field", "fields"))));
        }
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.contact.adopt",
                idempotencyKey,
                Map.of("id", contactId, "body", req),
                B2bContactAck.class,
                () -> {
                    Set<String> changed = support.audited(
                            http,
                            "b2b:contact:adopt",
                            TARGET,
                            x -> id,
                            Map.of("inquiryNo", req.inquiryNo(), "version", req.version(), "fields", req.fields()),
                            reason,
                            () -> companies.adoptDiff(id, req.version(), req.inquiryNo(), fields, viewer));
                    return new B2bContactAck(contactId, List.copyOf(changed));
                });
    }

    @Operation(
            operationId = "b2bAnonymizeContact",
            summary = "匿名化联系人（不可逆；须同时有 b2b:opportunity-lead 与 b2b:contact；理由必填，审计 b2b:contact:anonymize；可重跑）")
    @PostMapping("/{contactId}/anonymize")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bAnonymized anonymize(
            @PathVariable String contactId, @Valid @RequestBody B2bAnonymizeRequest req, HttpServletRequest http) {
        B2bAdminSupport.requirePermission(http, Permissions.B2B_CONTACT);
        long id = id(contactId);
        AnonymizeResult r = support.audited(
                http,
                "b2b:contact:anonymize",
                TARGET,
                x -> id,
                Map.of(),
                B2bAdminSupport.reason(req.reason()),
                () -> privacy.anonymize(id));
        // 库里已清干净并提交，再删对象；没删成的由每小时任务重试
        int pending = privacy.purgeFiles(id);
        return new B2bAnonymized(
                contactId, r.alreadyAnonymized(), r.opportunities(), r.inquiries(), r.attachments(), pending);
    }
}
