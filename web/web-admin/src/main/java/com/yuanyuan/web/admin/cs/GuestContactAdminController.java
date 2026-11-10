package com.yuanyuan.web.admin.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.cs.api.GuestContactApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站外请求方（游客联系表单）的联系方式：默认不展示，坐席点“查看联系方式”并填写理由后解密，记审计 cs:contact:view（含理由）
 * （隐私与合规“坐席默认看脱敏信息，查看完整联系方式需记审计”；一期收尾 A5，变更 iteration-4 #304）。
 */
@Tag(name = "admin-cs")
@RestController
@RequestMapping("/api/admin/v1/cs")
class GuestContactAdminController {

    private final GuestContactApi contacts;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    GuestContactAdminController(GuestContactApi contacts, AuditApi audit, TransactionTemplate tx) {
        this.contacts = contacts;
        this.audit = audit;
        this.tx = tx;
    }

    record GuestContactView(String caseNo, String email, String name, String phone, String address) {}

    record GuestReplyRequest(String requestId, String content) {}

    /** @param deliveryStatus SENT / PENDING（等待重投）/ FAILED / SUPPRESSED */
    record GuestReplyResponse(String caseNo, String deliveryStatus) {}

    @Operation(operationId = "csReplyGuest", summary = "回复游客（发邮件到工单的联系邮箱，坐席看不到地址；requestId 幂等，记审计，不记正文）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/guest-reply")
    GuestReplyResponse replyGuest(
            @PathVariable String caseNo, @RequestBody GuestReplyRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        GuestContactApi.GuestReplyResult r = contacts.reply(new GuestContactApi.GuestReplyCommand(
                caseNo, req == null ? null : req.requestId(), req == null ? null : req.content(), operator));
        if (r == null) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                "cs:guest:reply",
                "CASE",
                caseNo,
                Map.of("deliveryStatus", String.valueOf(r.deliveryStatus())),
                null,
                http.getRemoteAddr()));
        return new GuestReplyResponse(r.caseNo(), r.deliveryStatus());
    }

    /** @param reason 查看理由（必填，记入审计） */
    record GuestContactRevealRequest(String reason) {}

    @Operation(summary = "查看游客工单的联系方式（理由必填，解密，记审计 cs:contact:view）；不是站外请求方的工单 404")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/contact/reveal")
    GuestContactView reveal(
            @PathVariable String caseNo, @RequestBody GuestContactRevealRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        if (req == null || req.reason() == null || req.reason().isBlank()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.revealReasonRequired"),
                    Map.of("field", "reason"));
        }
        String reason = req.reason().trim().length() > 255
                ? req.reason().trim().substring(0, 255)
                : req.reason().trim();
        return tx.execute(st -> {
            GuestContactApi.ContactView v = contacts.revealContact(caseNo);
            if (v == null) {
                throw new BizException(CommonError.COMMON_NOT_FOUND);
            }
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    MerchantApi.SELF_SELLER_ID,
                    "cs:contact:view",
                    "CASE",
                    caseNo,
                    Map.of(),
                    reason,
                    http.getRemoteAddr()));
            return new GuestContactView(v.caseNo(), v.email(), v.name(), v.phone(), v.address());
        });
    }
}
