package com.yuanyuan.web.admin.cs;

import static com.yuanyuan.web.admin.cs.CsAdminDtos.enumOf;
import static com.yuanyuan.web.admin.cs.CsAdminDtos.id;
import static com.yuanyuan.web.admin.cs.CsAdminDtos.invalid;
import static com.yuanyuan.web.admin.cs.CsAdminDtos.money;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CounterNoticeInput;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.Ruling;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCounterContact;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCounterNoticeRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsNoticeDecisionRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsNoticeReviewRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsReasonRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsRuleCompensation;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsRuleRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsTakedownRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 投诉与举报（管理后台“投诉与举报”；客服 §3.2、§3.3；迭代 5 切片 5D）。权限：投诉判定与举报（REPORT）处置 cs:complaint；
 * 侵权通知（IP_NOTICE）的判定、下架、反通知、恢复或维持、查看反通知方联系方式与解除法律保留 cs:ip_notice（法务，敏感）。
 * 写操作与 AuditApi.record 同一事务，审计 action 形如 cs:complaint:rule、cs:notice:takedown。可执行判定在 cs 模块（详情 actions 同一套）。
 */
@Tag(name = "admin-cs")
@RestController
@RequestMapping("/api/admin/v1/cs")
class CsComplaintAdminController {

    private final OpsCaseApi cases;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    CsComplaintAdminController(OpsCaseApi cases, AuditApi audit, TransactionTemplate tx) {
        this.cases = cases;
        this.audit = audit;
        this.tx = tx;
    }

    @Operation(summary = "投诉判定（支持 / 驳回，理由双方可见；可组合赔付与下架；requestId 幂等）")
    @RequirePermission(Permissions.CS_COMPLAINT)
    @PostMapping("/cases/{caseNo}/ruling")
    void rule(@PathVariable String caseNo, @RequestBody CsRuleRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        if (req.requestId() == null || req.requestId().isBlank()) {
            throw invalid(
                    "requestId",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.requestIdRequired"));
        }
        Ruling ruling = enumOf(Ruling.class, req.ruling(), "ruling");
        List<Long> takedowns = req.takedownOfferIds() == null
                ? List.of()
                : req.takedownOfferIds().stream()
                        .filter(s -> s != null && !s.isBlank())
                        .map(s -> id(s, "takedownOfferIds"))
                        .toList();
        CreateCompensationCommand comp = compensation(req.compensation(), operator);
        if (comp != null && !Auth.admin(http).hasPermission(Permissions.CS_COMPENSATION)) {
            // 判定附带赔付与发起赔付同一权限（第 1 级创建即发券），只有 cs:complaint 不能借判定发钱
            throw new BizException(CommonError.COMMON_FORBIDDEN);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ruling", String.valueOf(ruling));
        detail.put("takedowns", takedowns.size());
        detail.put("compensation", comp == null ? "" : String.valueOf(comp.amount()));
        audited(
                http,
                "cs:complaint:rule",
                caseNo,
                detail,
                () -> cases.ruleComplaint(new OpsCaseApi.RuleComplaintCommand(
                        req.requestId().trim(), caseNo, ruling, req.reason(), takedowns, comp, null, operator)));
    }

    /** 赔付参数：来源、来源单号、买家与工单号由 cs 按工单补齐（这里只给类型、出资方、金额与发放方式）。 */
    static CreateCompensationCommand compensation(CsRuleCompensation c, long operator) {
        if (c == null) {
            return null;
        }
        Money amount = c.amount() == null
                        || c.amount().amount() == null
                        || c.amount().amount().isBlank()
                ? null
                : money(c.amount(), "compensation.amount");
        Money base = c.baseAmount() == null
                        || c.baseAmount().amount() == null
                        || c.baseAmount().amount().isBlank()
                ? null
                : money(c.baseAmount(), "compensation.baseAmount");
        BigDecimal multiple = null;
        if (c.multiple() != null && !c.multiple().isBlank()) {
            try {
                multiple = new BigDecimal(c.multiple().trim());
            } catch (NumberFormatException e) {
                throw invalid(
                        "compensation.multiple",
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownField", "multiple"));
            }
        }
        CompensationBearer bearer = enumOf(CompensationBearer.class, c.bearer(), "compensation.bearer");
        CompensationType type = enumOf(CompensationType.class, c.type(), "compensation.type");
        PayoutMethod method = enumOf(PayoutMethod.class, c.payoutMethod(), "compensation.payoutMethod");
        return new CreateCompensationCommand(
                null,
                null,
                null,
                null,
                null,
                0,
                bearer == CompensationBearer.SELLER ? MerchantApi.SELF_SELLER_ID : 0,
                bearer,
                type,
                base,
                multiple,
                amount,
                method,
                c.reason(),
                operator);
    }

    @Operation(summary = "举报 / 侵权通知判定（complete = false 时驳回并结案，给站外请求方发补正说明）")
    @RequirePermission({Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE})
    @PostMapping("/cases/{caseNo}/notice/review")
    void review(@PathVariable String caseNo, @RequestBody CsNoticeReviewRequest req, HttpServletRequest http) {
        long operator = requireNoticePermission(caseNo, http);
        boolean complete = req.complete() == null || req.complete();
        audited(
                http,
                "cs:notice:review",
                caseNo,
                Map.of("complete", complete),
                () -> cases.reviewNotice(caseNo, complete, req.reason(), operator));
    }

    @Operation(summary = "下架（商品封禁，原因带工单号；offerIds 为空取通知里的商品；只记录本通知实际封禁的商品）")
    @RequirePermission({Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE})
    @PostMapping("/cases/{caseNo}/notice/takedown")
    void takedown(
            @PathVariable String caseNo,
            @RequestBody(required = false) CsTakedownRequest req,
            HttpServletRequest http) {
        long operator = requireNoticePermission(caseNo, http);
        List<Long> ids = req == null || req.offerIds() == null
                ? List.of()
                : req.offerIds().stream()
                        .filter(s -> s != null && !s.isBlank())
                        .map(s -> id(s, "offerIds"))
                        .toList();
        audited(
                http,
                "cs:notice:takedown",
                caseNo,
                Map.of("offers", ids.size()),
                () -> cases.takedown(caseNo, ids, operator));
    }

    @Operation(summary = "登记版权反通知（§512(g)(3) 要素齐全；等待期按工作日计算，联系方式加密存证）")
    @RequirePermission(Permissions.CS_IP_NOTICE)
    @PostMapping("/cases/{caseNo}/notice/counter")
    void counter(@PathVariable String caseNo, @RequestBody CsCounterNoticeRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        CounterNoticeInput in = new CounterNoticeInput(
                req.statement(),
                req.materialLocation(),
                req.contactName(),
                req.contactEmail(),
                req.contactPhone(),
                req.contactAddress(),
                Boolean.TRUE.equals(req.consentToJurisdiction()),
                req.signature());
        audited(http, "cs:notice:counter", caseNo, Map.of(), () -> cases.recordCounterNotice(caseNo, in, operator));
    }

    @Operation(summary = "权利人告知已起诉（之后只能维持下架）")
    @RequirePermission(Permissions.CS_IP_NOTICE)
    @PostMapping("/cases/{caseNo}/notice/rights-holder-action")
    void rightsHolderAction(
            @PathVariable String caseNo, @RequestBody(required = false) CsReasonRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        audited(
                http,
                "cs:notice:rights-holder-action",
                caseNo,
                Map.of(),
                () -> cases.markRightsHolderAction(caseNo, req == null ? null : req.reason(), operator));
    }

    @Operation(
            operationId = "decideCaseNotice",
            summary = "恢复或维持（版权须等待期届满且权利人未起诉才能恢复：CS_RESTORE_NOT_DUE / CS_RESTORE_BLOCKED；恢复后商品为下架状态，需运营重新上架）")
    @RequirePermission({Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE})
    @PostMapping("/cases/{caseNo}/notice/decision")
    void decide(@PathVariable String caseNo, @RequestBody CsNoticeDecisionRequest req, HttpServletRequest http) {
        long operator = requireNoticePermission(caseNo, http);
        boolean restore = Boolean.TRUE.equals(req.restore());
        audited(
                http,
                restore ? "cs:notice:restore" : "cs:notice:uphold",
                caseNo,
                Map.of(),
                () -> cases.restoreOrUphold(caseNo, restore, req.reason(), operator));
    }

    @Operation(summary = "查看反通知方联系方式（法务转交权利人；理由必填，记审计 cs:notice:counter-contact:view）")
    @RequirePermission(Permissions.CS_IP_NOTICE)
    @PostMapping("/cases/{caseNo}/notice/counter-contact/reveal")
    CsCounterContact revealCounter(
            @PathVariable String caseNo, @RequestBody CsReasonRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        if (req == null || req.reason() == null || req.reason().isBlank()) {
            throw invalid(
                    "reason", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.revealReasonRequired"));
        }
        String reason = req.reason().trim().length() > 255
                ? req.reason().trim().substring(0, 255)
                : req.reason().trim();
        return tx.execute(st -> {
            OpsCaseApi.CounterContactView v = cases.revealCounterContact(caseNo);
            if (v == null) {
                throw new BizException(CommonError.COMMON_NOT_FOUND);
            }
            record(operator, "cs:notice:counter-contact:view", caseNo, Map.of(), reason, http);
            return new CsCounterContact(v.caseNo(), v.name(), v.email(), v.phone(), v.address());
        });
    }

    @Operation(summary = "解除工单法律保留（侵权通知自动保留；法务确认无未决主张后解除）")
    @RequirePermission(Permissions.CS_IP_NOTICE)
    @PostMapping("/cases/{caseNo}/legal-hold/release")
    void releaseHold(@PathVariable String caseNo, @RequestBody CsReasonRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        audited(
                http,
                "cs:case:legal-hold:release",
                caseNo,
                Map.of(),
                () -> cases.releaseLegalHold(caseNo, req == null ? null : req.reason(), operator));
    }

    // ---------------------------------------------------------------- 内部

    /** 侵权通知须持 cs:ip_notice；举报持 cs:complaint 或 cs:ip_notice 均可。 */
    private long requireNoticePermission(String caseNo, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (!p.hasPermission(Permissions.CS_IP_NOTICE)
                && cases.detail(caseNo).summary().type() == CaseType.IP_NOTICE) {
            throw new BizException(CommonError.COMMON_FORBIDDEN);
        }
        return p.accountId();
    }

    private void audited(
            HttpServletRequest http, String action, String caseNo, Map<String, Object> detail, Runnable call) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(st -> {
            call.run();
            record(operator, action, caseNo, detail, null, http);
        });
    }

    private void record(
            long operator,
            String action,
            String caseNo,
            Map<String, Object> detail,
            String reason,
            HttpServletRequest http) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                action,
                "CASE",
                caseNo,
                detail,
                reason,
                http.getRemoteAddr()));
    }
}
