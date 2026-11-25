package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.api.ContactPrivacyApi.AnonymizeResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAnonymizeRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAnonymized;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B2B 采购商联系人：匿名化（删除 / 更正请求，设计 22-B2B 贸易站 §6.4）。 */
@Tag(name = "admin-b2b-contact")
@RestController
@RequestMapping("/api/admin/v1/b2b/contacts")
class B2bContactController {

    private final ContactPrivacyApi privacy;
    private final B2bAdminSupport support;

    B2bContactController(ContactPrivacyApi privacy, B2bAdminSupport support) {
        this.privacy = privacy;
        this.support = support;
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
                "b2b_contact",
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
