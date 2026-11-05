package com.yuanyuan.web.admin.cs;

import static com.yuanyuan.web.admin.cs.CsAdminDtos.enumOf;
import static com.yuanyuan.web.admin.cs.CsAdminDtos.id;
import static com.yuanyuan.web.admin.cs.CsAdminDtos.invalid;
import static com.yuanyuan.web.admin.cs.CsAdminDtos.money;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsSidebarApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsApprovalRuleItem;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsApproveRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsAssignRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCaseDetail;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCaseItem;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCasePage;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCompensationItem;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCompensationPage;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCompensationRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsLinkRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsMoney;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsNoResponse;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsNoteRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsPayoutRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsReasonRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsResolveRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebar;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsStatusRequest;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsTransferRequest;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 客服工作台（管理后台页面 24）与赔付单（页面 26）。权限：工单 cs:case；发起赔付 cs:compensation；审批 cs:compensation:approve（敏感）；
 * 人工打款登记 cs:compensation:payout（敏感）。写操作与 AuditApi.record 在同一事务（TransactionTemplate），审计 action 形如 cs:case:assign；
 * 工单详情（含侧栏的订单、物流、售后摘要）属于个人信息访问，每次查看记审计 cs:case:view（隐私与合规“访问审计”）。
 * 审批额度由权限点换算：cs:compensation:approve → 3（第 2 级与第 3 级双人复核，两人须不同且都不是发起人），仅 cs:compensation → 1（变更 #126）。
 */
@Tag(name = "admin-cs")
@RestController
@RequestMapping("/api/admin/v1/cs")
class CsAdminController {

    private final OpsCaseApi cases;
    private final CsSidebarApi sidebar;
    private final CsSidebarAssembler assembler;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    CsAdminController(
            OpsCaseApi cases,
            CsSidebarApi sidebar,
            CsSidebarAssembler assembler,
            AuditApi audit,
            TransactionTemplate tx) {
        this.cases = cases;
        this.sidebar = sidebar;
        this.assembler = assembler;
        this.audit = audit;
        this.tx = tx;
    }

    static int approverMaxLevel(SessionPrincipal p) {
        if (p.hasPermission(Permissions.CS_COMPENSATION_APPROVE)) {
            return 3;
        }
        return p.hasPermission(Permissions.CS_COMPENSATION) ? 1 : 0;
    }

    // ---------------------------------------------------------------- 工单

    @Operation(summary = "统一队列（按处理时限剩余时间排序；sla = BREACHING 即将超时 / BREACHED 已超时；默认不含已关闭）")
    @RequirePermission({Permissions.CS_CASE, Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE})
    @GetMapping("/cases")
    CsCasePage queue(
            @RequestParam(required = false) String queue,
            @RequestParam(required = false) List<String> types,
            @RequestParam(required = false) List<String> statuses,
            @RequestParam(required = false) String assigneeId,
            @RequestParam(required = false, defaultValue = "false") boolean mine,
            @RequestParam(required = false) String sla,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        Long assignee = mine
                ? Long.valueOf(Auth.admin(http).accountId())
                : assigneeId == null || assigneeId.isBlank() ? null : id(assigneeId, "assigneeId");
        PageResult<com.yuanyuan.cs.api.CaseSummaryView> r = cases.queue(new OpsCaseApi.CaseQueueQuery(
                queue == null || queue.isBlank() ? null : queue,
                types == null
                        ? null
                        : types.stream()
                                .map(t -> enumOf(CaseType.class, t, "types"))
                                .toList(),
                statuses == null
                        ? null
                        : statuses.stream()
                                .map(s -> enumOf(CaseStatus.class, s, "statuses"))
                                .toList(),
                assignee,
                slaFilter(sla),
                keyword,
                new PageQuery(page, size)));
        return new CsCasePage(r.items().stream().map(CsCaseItem::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(summary = "工单详情（时间线、赔付、可执行动作）与侧栏（订单、物流、售后、赔付摘要，个人信息脱敏）；每次查看记审计")
    @RequirePermission(Permissions.CS_CASE)
    @GetMapping("/cases/{caseNo}")
    CsCaseDetail detail(@PathVariable String caseNo, HttpServletRequest http) {
        CaseDetailView d = cases.detail(caseNo);
        CsSidebar s = assembler.assemble(sidebar.lookupByCase(caseNo));
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(st -> record(
                operator,
                "cs:case:view",
                "CASE",
                caseNo,
                Map.of("orders", s.orders().size()),
                http));
        return CsCaseDetail.of(d, s);
    }

    @Operation(summary = "认领或分派（assigneeId 为空即认领给自己）；也用于把等待中的工单恢复为处理中")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/assign")
    void assign(
            @PathVariable String caseNo, @RequestBody(required = false) CsAssignRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        long assignee =
                req == null || req.assigneeId() == null || req.assigneeId().isBlank()
                        ? operator
                        : id(req.assigneeId(), "assigneeId");
        audited(http, "cs:case:assign", caseNo, Map.of("assigneeId", String.valueOf(assignee)), () -> {
            cases.assign(caseNo, assignee, operator);
            return null;
        });
    }

    @Operation(summary = "转派到其他队列（清空处理人）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/transfer")
    void transfer(@PathVariable String caseNo, @RequestBody CsTransferRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        audited(http, "cs:case:transfer", caseNo, Map.of("targetQueue", String.valueOf(req.targetQueue())), () -> {
            cases.transfer(caseNo, req.targetQueue(), req.reason(), operator);
            return null;
        });
    }

    @Operation(summary = "内部备注（visibleTo = INTERNAL）或回复请求方（REQUESTER / ALL：记首次响应并发邮件提醒，邮件不含回复正文）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/notes")
    void note(@PathVariable String caseNo, @RequestBody CsNoteRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        String vis = req.visibleTo() == null || req.visibleTo().isBlank() ? "INTERNAL" : req.visibleTo();
        audited(http, "cs:case:note", caseNo, Map.of("visibleTo", vis), () -> {
            cases.addNote(caseNo, req.content(), vis, operator);
            return null;
        });
    }

    @Operation(summary = "状态流转（ASSIGNED / WAIT_REQUESTER / WAIT_INTERNAL / CLOSED；结案与重开用专门接口）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/status")
    void status(@PathVariable String caseNo, @RequestBody CsStatusRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        CaseStatus target = enumOf(CaseStatus.class, req.target(), "target");
        if (target == null) {
            throw invalid(
                    "target", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.targetRequired"));
        }
        audited(http, "cs:case:status", caseNo, Map.of("target", target.name()), () -> {
            cases.changeStatus(caseNo, target, operator);
            return null;
        });
    }

    @Operation(
            summary =
                    "结案（resolutionCode：ANSWERED / ORDER_CHANGED / VIA_AFTERSALE / COMPENSATED / REJECTED / DUPLICATE）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/resolve")
    void resolve(@PathVariable String caseNo, @RequestBody CsResolveRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        audited(http, "cs:case:resolve", caseNo, Map.of("resolutionCode", String.valueOf(req.resolutionCode())), () -> {
            cases.resolve(caseNo, req.resolutionCode(), req.summary(), operator);
            return null;
        });
    }

    @Operation(summary = "重开（结案 7 天内）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/reopen")
    void reopen(
            @PathVariable String caseNo, @RequestBody(required = false) CsReasonRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        audited(http, "cs:case:reopen", caseNo, Map.of(), () -> {
            cases.reopen(caseNo, req == null ? null : req.reason(), operator);
            return null;
        });
    }

    @Operation(summary = "关联订单 / 售后单（订单须属于工单的买家）")
    @RequirePermission(Permissions.CS_CASE)
    @PostMapping("/cases/{caseNo}/link")
    void link(@PathVariable String caseNo, @RequestBody CsLinkRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("orderNo", req.orderNo());
        detail.put("aftersaleNo", req.aftersaleNo());
        audited(http, "cs:case:link", caseNo, detail, () -> {
            cases.linkOrder(caseNo, req.orderNo(), req.aftersaleNo(), operator);
            return null;
        });
    }

    // ---------------------------------------------------------------- 赔付

    @Operation(summary = "发起赔付（工单内安抚赔付；按金额阈值自动通过或进入审批，第 1 级通过即发赔付券；requestId 幂等）")
    @RequirePermission(Permissions.CS_COMPENSATION)
    @PostMapping("/compensations")
    CsNoResponse createCompensation(@RequestBody CsCompensationRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        if (req.requestId() == null || req.requestId().isBlank()) {
            throw invalid(
                    "requestId",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.requestIdRequired"));
        }
        CompensationType type = enumOf(CompensationType.class, req.type(), "type");
        CompensationBearer bearer = enumOf(CompensationBearer.class, req.bearer(), "bearer");
        PayoutMethod method = enumOf(PayoutMethod.class, req.payoutMethod(), "payoutMethod");
        CompensationType t = type == null ? CompensationType.GOODWILL : type;
        CompensationBearer b = bearer == null ? CompensationBearer.PLATFORM : bearer;
        var amount = money(req.amount(), "amount");
        long userId = req.userId() == null || req.userId().isBlank() ? 0 : id(req.userId(), "userId");
        CreateCompensationCommand cmd = new CreateCompensationCommand(
                req.requestId(),
                CompensationSource.GOODWILL,
                req.requestId(),
                req.caseNo(),
                req.orderNo(),
                userId,
                b == CompensationBearer.SELLER ? MerchantApi.SELF_SELLER_ID : 0,
                b,
                t,
                null,
                null,
                amount,
                method == null ? PayoutMethod.COUPON : method,
                req.reason(),
                operator);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("caseNo", req.caseNo());
        detail.put("amount", amount.toPlainString());
        detail.put("type", t.name());
        detail.put("bearer", b.name());
        String no =
                audited(http, "cs:compensation:create", req.requestId(), detail, () -> cases.createCompensation(cmd));
        return new CsNoResponse(no);
    }

    @Operation(summary = "赔付单列表（来源、出资方、状态、买家、订单、时间）")
    @RequirePermission({
        Permissions.CS_COMPENSATION,
        Permissions.CS_COMPENSATION_APPROVE,
        Permissions.CS_COMPENSATION_PAYOUT
    })
    @GetMapping("/compensations")
    CsCompensationPage listCompensations(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) String bearer,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<CompensationView> r = cases.listCompensations(new OpsCaseApi.CompensationQuery(
                enumOf(CompensationStatus.class, status, "status"),
                enumOf(CompensationSource.class, sourceType, "sourceType"),
                enumOf(CompensationBearer.class, bearer, "bearer"),
                userId == null || userId.isBlank() ? null : id(userId, "userId"),
                orderNo == null || orderNo.isBlank() ? null : orderNo,
                createdFrom,
                createdTo,
                new PageQuery(page, size)));
        return new CsCompensationPage(
                r.items().stream().map(CsCompensationItem::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(summary = "赔付单详情")
    @RequirePermission({
        Permissions.CS_COMPENSATION,
        Permissions.CS_COMPENSATION_APPROVE,
        Permissions.CS_COMPENSATION_PAYOUT
    })
    @GetMapping("/compensations/{no}")
    CsCompensationItem getCompensation(@PathVariable String no) {
        return CsCompensationItem.of(cases.getCompensation(no));
    }

    @Operation(summary = "审批或驳回（审批人不得为发起人；第 3 级两名复核人不得相同；通过后赔付券立即发放）")
    @RequirePermission(Permissions.CS_COMPENSATION_APPROVE)
    @PostMapping("/compensations/{no}/approve")
    void approve(@PathVariable String no, @RequestBody CsApproveRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        boolean ok = req.approved() == null || req.approved();
        int level = approverMaxLevel(p);
        audited(
                http,
                ok ? "cs:compensation:approve" : "cs:compensation:reject",
                no,
                Map.of("approverMaxLevel", level),
                () -> {
                    cases.approveCompensation(no, ok, req.comment(), level, p.accountId());
                    return null;
                });
    }

    @Operation(summary = "登记人工打款凭证号（财务；收款账户线下核实，不入库）")
    @RequirePermission(Permissions.CS_COMPENSATION_PAYOUT)
    @PostMapping("/compensations/{no}/payout")
    void payout(@PathVariable String no, @RequestBody CsPayoutRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        audited(http, "cs:compensation:payout", no, Map.of(), () -> {
            cases.registerPayout(no, req.payoutRef(), operator);
            return null;
        });
    }

    @Operation(summary = "赔付审批阈值（只读；修改需双人复核，随后续迭代）")
    @RequirePermission({Permissions.CS_COMPENSATION, Permissions.CS_COMPENSATION_APPROVE})
    @GetMapping("/compensation-rules")
    List<CsApprovalRuleItem> rules() {
        return cases.listApprovalRules().stream()
                .map(r ->
                        new CsApprovalRuleItem(r.type().name(), r.level(), CsMoney.of(r.maxAmount()), r.approverRole()))
                .toList();
    }

    // ---------------------------------------------------------------- 内部

    private <T> T audited(
            HttpServletRequest http, String action, String target, Map<String, Object> detail, Supplier<T> call) {
        long operator = Auth.admin(http).accountId();
        return tx.execute(st -> {
            T result = call.get();
            record(
                    operator,
                    action,
                    action.startsWith("cs:compensation") ? "COMPENSATION" : "CASE",
                    target,
                    detail,
                    http);
            return result;
        });
    }

    private void record(
            long operator,
            String action,
            String targetType,
            String target,
            Map<String, Object> detail,
            HttpServletRequest http) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                action,
                targetType,
                target,
                detail,
                null,
                http.getRemoteAddr()));
    }

    /** 工单队列的处理时限筛选：BREACHING 即将超时、BREACHED 已超时（cs 查询参数为字符串，这里先按枚举校验）。 */
    enum SlaFilter {
        BREACHING,
        BREACHED,
        ESCALATED
    }

    static String slaFilter(String sla) {
        if (sla == null || sla.isBlank()) {
            return null;
        }
        try {
            return SlaFilter.valueOf(sla).name();
        } catch (IllegalArgumentException e) {
            throw invalid("sla", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.slaFilterInvalid"));
        }
    }
}
