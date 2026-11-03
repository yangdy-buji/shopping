package com.yuanyuan.web.admin.payment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.PaymentAdminApi;
import com.yuanyuan.payment.api.PaymentAdminApi.DisputeDetailView;
import com.yuanyuan.payment.api.PaymentAdminApi.DisputeView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * 管理后台“支付与退款 · 拒付”（管理后台 #12；支付 PaymentAdminApi；变更 iteration-4 #42、#43）：列表（按举证截止）、详情（证据草稿、支付事实、提交记录）、
 * 指派与备注、证据草稿、提交证据（经渠道）、接受拒付发起与复核（双人：复核人 ≠ 发起人，权限 payment:dispute:accept）。
 * 写操作记审计：本地操作与审计同一事务；调渠道的操作（提交证据、复核接受）在支付侧先登记、事务外调渠道，审计在调用成功后记录（渠道失败也记一条失败审计）。
 * 证据正文可能含收件人姓名地址：审计只记字段名，不记正文。
 * 迭代 4 收尾：“生成证据草稿”由 {@link DisputeEvidenceAssembler} 在本层聚合交易 / 履约 / 客服数据（变更 iteration-4 #134）。
 */
@Tag(name = "admin-payment-dispute")
@RestController
@RequestMapping("/api/admin/v1/payment/disputes")
class DisputeAdminController {

    private static final Set<String> STATUSES =
            Set.of("OPEN", "UNDER_REVIEW", "WON", "LOST", "ACCEPTED", "INQUIRY_CLOSED");

    private final PaymentAdminApi payments;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final DisputeEvidenceAssembler assembler;

    DisputeAdminController(
            PaymentAdminApi payments, AuditApi audit, TransactionTemplate tx, DisputeEvidenceAssembler assembler) {
        this.payments = payments;
        this.audit = audit;
        this.tx = tx;
        this.assembler = assembler;
    }

    record DisputeMoney(String amount, String currency) {
        static DisputeMoney of(Money m) {
            return m == null
                    ? null
                    : new DisputeMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record DisputeRow(
            String disputeNo,
            String payNo,
            String txnNo,
            String parentOrderNo,
            DisputeMoney amount,
            String reason,
            String status,
            String channelStatus,
            Instant evidenceDueBy,
            boolean evidenceDraftReady,
            Instant evidenceSubmittedAt,
            boolean acceptPending,
            String assigneeId,
            Instant openedAt,
            Instant closedAt) {
        static DisputeRow of(DisputeView v) {
            return new DisputeRow(
                    v.disputeNo(),
                    v.payNo(),
                    v.txnNo(),
                    v.parentOrderNo(),
                    DisputeMoney.of(v.amount()),
                    v.reason(),
                    v.status(),
                    v.channelStatus(),
                    v.evidenceDueBy(),
                    v.evidenceDraftReady(),
                    v.evidenceSubmittedAt(),
                    v.acceptPending(),
                    v.assigneeId() == null ? null : String.valueOf(v.assigneeId()),
                    v.openedAt(),
                    v.closedAt());
        }
    }

    record DisputeSubmission(
            String submissionNo,
            String action,
            String status,
            String channelStatus,
            String failCode,
            List<String> fieldNames,
            String operatorId,
            Instant createdAt) {}

    record DisputeDetail(
            DisputeRow dispute,
            Map<String, String> evidenceDraft,
            Map<String, String> paymentFacts,
            String acceptedBy,
            String acceptApprovedBy,
            String remark,
            List<DisputeSubmission> submissions) {
        static DisputeDetail of(DisputeDetailView v) {
            return new DisputeDetail(
                    DisputeRow.of(v.dispute()),
                    v.evidenceDraft(),
                    v.paymentFacts(),
                    v.acceptedBy() == null ? null : String.valueOf(v.acceptedBy()),
                    v.acceptApprovedBy() == null ? null : String.valueOf(v.acceptApprovedBy()),
                    v.remark(),
                    v.submissions().stream()
                            .map(s -> new DisputeSubmission(
                                    s.submissionNo(),
                                    s.action(),
                                    s.status(),
                                    s.channelStatus(),
                                    s.failCode(),
                                    s.fieldNames(),
                                    String.valueOf(s.operatorId()),
                                    s.createdAt()))
                            .toList());
        }
    }

    record DisputeUpdateRequest(String assigneeId, String remark) {}

    record DisputeEvidenceRequest(Map<String, String> fields) {}

    record DisputeAcceptRequest(String remark) {}

    /** @param overwrite true = 汇总结果覆盖同名字段；默认只补空字段（保留运营已编辑的内容） */
    record DisputeAssembleRequest(Boolean overwrite) {}

    /**
     * @param filledFields 本次由汇总填入的字段
     * @param unavailable 取不到的来源（order / shipping / support / shipping_address / refund_policy_url / customer_purchase_ip / billing_address），由运营按需补充
     */
    record DisputeAssembleResult(DisputeDetail detail, List<String> filledFields, List<String> unavailable) {}

    record DisputeReviewRequest(Boolean approved) {}

    @Operation(
            summary =
                    "拒付列表（status：OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED / INQUIRY_CLOSED；keyword：拒付号 / 支付单号 / 父单号 / 渠道拒付号）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @GetMapping
    PageResult<DisputeRow> listDisputes(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownStatus"));
        }
        return payments.listDisputes(new PaymentAdminApi.DisputeQuery(status, keyword, new PageQuery(page, size)))
                .map(DisputeRow::of);
    }

    @Operation(summary = "可提交的证据字段（渠道文本字段）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @GetMapping("/evidence-fields")
    List<String> disputeEvidenceFields() {
        return payments.evidenceFields();
    }

    @Operation(summary = "拒付详情（证据草稿、支付侧事实、证据提交记录）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @GetMapping("/{disputeNo}")
    DisputeDetail disputeDetail(@PathVariable String disputeNo) {
        return DisputeDetail.of(payments.getDispute(disputeNo));
    }

    @Operation(summary = "指派与备注（状态只随渠道推进）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @PutMapping("/{disputeNo}")
    DisputeRow updateDispute(
            @PathVariable String disputeNo, @RequestBody DisputeUpdateRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        Long assignee = parseId(req.assigneeId());
        return tx.execute(s -> {
            DisputeView v = payments.updateDispute(
                    new PaymentAdminApi.UpdateDisputeCommand(disputeNo, assignee, req.remark(), op));
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("assigneeId", assignee);
            record(http, op, "payment:dispute:update", disputeNo, d, req.remark());
            return DisputeRow.of(v);
        });
    }

    @Operation(summary = "保存证据草稿（只存本地；字段名见 evidence-fields）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @PutMapping("/{disputeNo}/evidence")
    DisputeDetail saveEvidence(
            @PathVariable String disputeNo, @RequestBody DisputeEvidenceRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return tx.execute(s -> {
            DisputeDetailView v = payments.saveDisputeEvidence(disputeNo, req.fields(), op);
            record(http, op, "payment:dispute:evidence_save", disputeNo, fieldNames(v.evidenceDraft()), null);
            return DisputeDetail.of(v);
        });
    }

    @Operation(summary = "生成证据草稿：汇总订单与行、收货信息、物流轨迹与签收证明、客服工单摘要、退款政策（只补空字段，overwrite = true 覆盖）；运营核对后再提交")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @PostMapping("/{disputeNo}/evidence/assemble")
    DisputeAssembleResult assembleEvidence(
            @PathVariable String disputeNo,
            @RequestBody(required = false) DisputeAssembleRequest req,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        DisputeDetailView current = payments.getDispute(disputeNo);
        DisputeEvidenceAssembler.Assembled a = assembler.assemble(current);
        boolean overwrite = req != null && Boolean.TRUE.equals(req.overwrite());
        Map.Entry<Map<String, String>, List<String>> merged =
                DisputeEvidenceAssembler.merge(current.evidenceDraft(), a.fields(), overwrite);
        return tx.execute(s -> {
            DisputeDetailView v = payments.saveDisputeEvidence(disputeNo, merged.getKey(), op);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("filled", merged.getValue());
            d.put("unavailable", a.unavailable());
            d.put("overwrite", overwrite);
            record(http, op, "payment:dispute:evidence_assemble", disputeNo, d, null);
            return new DisputeAssembleResult(DisputeDetail.of(v), merged.getValue(), a.unavailable());
        });
    }

    @Operation(summary = "把证据草稿提交给渠道（提交后不可再改）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE)
    @PostMapping("/{disputeNo}/evidence/submit")
    DisputeDetail submitEvidence(@PathVariable String disputeNo, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        DisputeDetailView v;
        try {
            v = payments.submitDisputeEvidence(disputeNo, op);
        } catch (BizException e) {
            tx.executeWithoutResult(s ->
                    record(http, op, "payment:dispute:evidence_submit", disputeNo, Map.of("result", e.code()), null));
            throw e;
        }
        tx.executeWithoutResult(s ->
                record(http, op, "payment:dispute:evidence_submit", disputeNo, fieldNames(v.evidenceDraft()), null));
        return DisputeDetail.of(v);
    }

    @Operation(summary = "发起接受拒付（不抗辩），等待另一人复核")
    @RequirePermission(Permissions.PAYMENT_DISPUTE_ACCEPT)
    @PostMapping("/{disputeNo}/accept")
    DisputeRow requestAccept(
            @PathVariable String disputeNo,
            @RequestBody(required = false) DisputeAcceptRequest req,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String remark = req == null ? null : req.remark();
        return tx.execute(s -> {
            DisputeView v = payments.requestAcceptDispute(disputeNo, op, remark);
            record(http, op, "payment:dispute:accept_request", disputeNo, Map.of(), remark);
            return DisputeRow.of(v);
        });
    }

    @Operation(summary = "复核接受拒付（复核人须不同于发起人；approved = true 调渠道接受，false 撤回）")
    @RequirePermission(Permissions.PAYMENT_DISPUTE_ACCEPT)
    @PostMapping("/{disputeNo}/accept/review")
    DisputeRow reviewAccept(
            @PathVariable String disputeNo, @RequestBody DisputeReviewRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null || req.approved() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.approvedIsRequired"));
        }
        DisputeView v;
        try {
            v = payments.approveAcceptDispute(disputeNo, op, req.approved());
        } catch (BizException e) {
            tx.executeWithoutResult(s -> record(
                    http,
                    op,
                    "payment:dispute:accept_review",
                    disputeNo,
                    Map.of("approved", req.approved(), "result", e.code()),
                    null));
            throw e;
        }
        tx.executeWithoutResult(s ->
                record(http, op, "payment:dispute:accept_review", disputeNo, Map.of("approved", req.approved()), null));
        return DisputeRow.of(v);
    }

    private static Map<String, Object> fieldNames(Map<String, String> draft) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("fields", draft == null ? List.of() : List.copyOf(draft.keySet()));
        return d;
    }

    private static Long parseId(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidAssigneeId"));
        }
    }

    private void record(
            HttpServletRequest http,
            long operator,
            String action,
            String disputeNo,
            Map<String, Object> detail,
            String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                action,
                "DISPUTE",
                disputeNo,
                detail,
                reason,
                http.getRemoteAddr()));
    }
}
