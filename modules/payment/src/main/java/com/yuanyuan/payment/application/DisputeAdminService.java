package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.payment.api.PaymentAdminApi;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.domain.DisputeRules;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.DisputeMapper;
import com.yuanyuan.payment.infrastructure.DisputeMapper.DisputeRow;
import com.yuanyuan.payment.infrastructure.DisputeMapper.EvidenceRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 拒付后台（PaymentAdminApi；管理后台 #12；变更 iteration-4 #42、#43）。
 *
 * <ul>
 *   <li>本地操作（指派、证据草稿、发起 / 撤回接受）用调用方事务（REQUIRED），web-admin 的审计与之同一事务提交
 *   <li>调渠道的操作（提交证据、复核接受）：先在独立事务内校验与登记，渠道调用不在数据库事务内，结果再用独立事务回写；
 *       结案仍以渠道 charge.dispute.closed 为准（{@link DisputeProcessor}）
 *   <li>证据字段只收渠道文本字段白名单；证据可能含收件人姓名地址，只存库与发渠道，不进日志与事件
 * </ul>
 * 设计中的 EvidenceAssembler（汇总物流轨迹、下单 IP 与设备、3DS 结果、条款版本自动生成草稿）需要读履约与交易数据，而支付的依赖只有 config 与
 * channel-payment，本迭代改为运营在后台录入，支付侧只提供已知的支付事实（卡品牌尾号、付款时间等）作参考（变更 #43，待用户确认）。
 */
@Service
class DisputeAdminService implements PaymentAdminApi {

    private static final Logger log = LoggerFactory.getLogger(DisputeAdminService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, String>> MAP = new TypeReference<>() {};

    /** 与 channel-payment 的 Stripe 证据文本字段白名单一致。 */
    static final List<String> EVIDENCE_FIELDS = List.of(
            "product_description",
            "customer_name",
            "customer_email_address",
            "customer_purchase_ip",
            "billing_address",
            "shipping_address",
            "shipping_carrier",
            "shipping_tracking_number",
            "shipping_date",
            "service_date",
            "access_activity_log",
            "refund_policy_disclosure",
            "refund_refusal_explanation",
            "cancellation_policy_disclosure",
            "cancellation_rebuttal",
            "duplicate_charge_explanation",
            "uncategorized_text");

    private final PaySupport s;
    private final DisputeMapper disputes;
    private final PayTransactionMapper txns;
    private final ChannelPaymentApi channel;

    DisputeAdminService(PaySupport s, DisputeMapper disputes, PayTransactionMapper txns, ChannelPaymentApi channel) {
        this.s = s;
        this.disputes = disputes;
        this.txns = txns;
        this.channel = channel;
    }

    @Override
    public List<String> evidenceFields() {
        return EVIDENCE_FIELDS;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<DisputeView> listDisputes(DisputeQuery q) {
        PageQuery page = q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
        String status = q == null || q.status() == null || q.status().isBlank()
                ? null
                : q.status().trim();
        String keyword = q == null || q.keyword() == null || q.keyword().isBlank()
                ? null
                : q.keyword().trim();
        List<DisputeView> items = disputes.search(status, keyword, page.size(), page.offset()).stream()
                .map(DisputeAdminService::view)
                .toList();
        return PageResult.of(items, disputes.count(status, keyword), page);
    }

    @Override
    @Transactional(readOnly = true)
    public DisputeDetailView getDispute(String disputeNo) {
        return detail(require(disputeNo));
    }

    @Override
    @Transactional
    public DisputeView updateDispute(UpdateDisputeCommand cmd) {
        DisputeRow r = lock(cmd.disputeNo());
        if (cmd.assigneeId() != null) {
            r.assigneeId = cmd.assigneeId();
        }
        if (cmd.remark() != null) {
            r.remark = truncate(cmd.remark(), 1000);
        }
        save(r);
        return view(r);
    }

    @Override
    @Transactional
    public DisputeDetailView saveDisputeEvidence(String disputeNo, Map<String, String> fields, long operatorId) {
        Map<String, String> clean = validate(fields);
        DisputeRow r = lock(disputeNo);
        editable(r);
        r.evidenceDraft = JSON.writeValueAsString(clean);
        save(r);
        return detail(r);
    }

    @Override
    public DisputeDetailView submitDisputeEvidence(String disputeNo, long operatorId) {
        DisputeRow r = s.tx(st -> {
            DisputeRow x = lock(disputeNo);
            editable(x);
            if (draft(x).isEmpty()) {
                throw new BizException(PaymentError.PAY_DISPUTE_EVIDENCE_INVALID);
            }
            return x;
        });
        Map<String, String> fields = draft(r);
        String submissionNo = s.no("DE");
        DisputeQueryResult res;
        try {
            res = channel.submitDisputeEvidence(
                    new DisputeEvidenceCommand(r.provider, r.channelDisputeId, submissionNo, fields, true));
        } catch (BizException e) {
            log.warn("dispute evidence submit failed: dispute={} code={}", disputeNo, e.code());
            s.tx(st -> disputes.insertEvidence(
                    evidence(submissionNo, disputeNo, fields, "FAILED", null, e.code(), operatorId)));
            throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
        }
        return s.tx(st -> {
            disputes.insertEvidence(evidence(submissionNo, disputeNo, fields, "SENT", res.status(), null, operatorId));
            DisputeRow x = lock(disputeNo);
            x.evidenceSubmittedAt = s.nowUtc();
            x.channelStatus = res.status() == null ? x.channelStatus : res.status();
            String target = DisputeRules.target(res.status(), x.acceptApprovedBy != null);
            if (target != null && !DisputeRules.isFinal(target) && !DisputeRules.isFinal(x.status)) {
                x.status = target;
            }
            save(x);
            return detail(x);
        });
    }

    @Override
    @Transactional
    public DisputeView requestAcceptDispute(String disputeNo, long operatorId, String remark) {
        DisputeRow r = lock(disputeNo);
        editable(r);
        if (r.acceptRequestedAt != null) {
            throw new BizException(
                    PaymentError.PAY_DISPUTE_STATE,
                    MessageText.variant(PaymentError.PAY_DISPUTE_STATE, "acceptAlreadyRequested"));
        }
        r.acceptedBy = operatorId;
        r.acceptRequestedAt = s.nowUtc();
        if (remark != null && !remark.isBlank()) {
            r.remark = truncate(remark, 1000);
        }
        save(r);
        return view(r);
    }

    @Override
    public DisputeView approveAcceptDispute(String disputeNo, long reviewerId, boolean approved) {
        DisputeRow r = s.tx(st -> {
            DisputeRow x = lock(disputeNo);
            if (DisputeRules.isFinal(x.status)) {
                throw new BizException(PaymentError.PAY_DISPUTE_STATE);
            }
            if (x.acceptRequestedAt == null || x.acceptedBy == null || x.acceptedBy == reviewerId) {
                throw new BizException(PaymentError.PAY_DISPUTE_REVIEW_REQUIRED);
            }
            if (!approved) {
                x.acceptedBy = null;
                x.acceptRequestedAt = null;
                save(x);
                return x;
            }
            if (x.acceptApprovedBy == null) {
                x.acceptApprovedBy = reviewerId;
                save(x);
            }
            return x;
        });
        if (!approved) {
            return view(r);
        }
        DisputeQueryResult res;
        try {
            res = channel.acceptDispute(r.provider, r.channelDisputeId);
        } catch (BizException e) {
            // 复核记录保留（渠道结案后仍按 ACCEPTED 记）；渠道失败可再次复核重试
            log.warn("dispute accept failed: dispute={} code={}", disputeNo, e.code());
            throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
        }
        return s.tx(st -> {
            DisputeRow x = lock(disputeNo);
            if (res.status() != null) {
                x.channelStatus = res.status();
            }
            save(x);
            return view(x);
        });
    }

    // ---------------------------------------------------------------- 工具

    private DisputeRow require(String disputeNo) {
        DisputeRow r = disputeNo == null ? null : disputes.find(disputeNo.trim());
        if (r == null) {
            throw new BizException(PaymentError.PAY_DISPUTE_NOT_FOUND);
        }
        return r;
    }

    private DisputeRow lock(String disputeNo) {
        DisputeRow r = disputeNo == null ? null : disputes.lock(disputeNo.trim());
        if (r == null) {
            throw new BizException(PaymentError.PAY_DISPUTE_NOT_FOUND);
        }
        return r;
    }

    private void save(DisputeRow r) {
        LocalDateTime now = s.nowUtc();
        if (disputes.update(r, now) == 0) {
            throw new BizException(
                    PaymentError.PAY_DISPUTE_STATE,
                    MessageText.variant(PaymentError.PAY_DISPUTE_STATE, "concurrentUpdate"));
        }
        r.version = r.version + 1;
        r.updatedAt = now;
    }

    /** 问询期间也可准备证据；已结案或已提交不可再改。 */
    private static void editable(DisputeRow r) {
        if (DisputeRules.isFinal(r.status) || r.evidenceSubmittedAt != null) {
            throw new BizException(PaymentError.PAY_DISPUTE_STATE);
        }
    }

    static Map<String, String> validate(Map<String, String> fields) {
        if (fields == null || fields.isEmpty()) {
            throw new BizException(PaymentError.PAY_DISPUTE_EVIDENCE_INVALID);
        }
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (!EVIDENCE_FIELDS.contains(e.getKey())) {
                throw new BizException(
                        PaymentError.PAY_DISPUTE_EVIDENCE_INVALID,
                        MessageText.variant(PaymentError.PAY_DISPUTE_EVIDENCE_INVALID, "unsupportedField", e.getKey()));
            }
            String v = e.getValue() == null ? "" : e.getValue().trim();
            if (v.length() > 20000) {
                throw new BizException(
                        PaymentError.PAY_DISPUTE_EVIDENCE_INVALID,
                        MessageText.variant(PaymentError.PAY_DISPUTE_EVIDENCE_INVALID, "fieldTooLong", e.getKey()));
            }
            if (!v.isEmpty()) {
                out.put(e.getKey(), v);
            }
        }
        if (out.isEmpty()) {
            throw new BizException(PaymentError.PAY_DISPUTE_EVIDENCE_INVALID);
        }
        return out;
    }

    private static Map<String, String> draft(DisputeRow r) {
        return r.evidenceDraft == null || r.evidenceDraft.isBlank() ? Map.of() : JSON.readValue(r.evidenceDraft, MAP);
    }

    private EvidenceRow evidence(
            String no,
            String disputeNo,
            Map<String, String> fields,
            String status,
            String channelStatus,
            String failCode,
            long operatorId) {
        EvidenceRow e = new EvidenceRow();
        e.id = s.ids.nextId();
        e.submissionNo = no;
        e.disputeNo = disputeNo;
        e.action = "SUBMIT";
        e.fields = JSON.writeValueAsString(fields);
        e.status = status;
        e.channelStatus = channelStatus;
        e.failCode = failCode;
        e.operatorId = operatorId;
        e.createdAt = s.nowUtc();
        return e;
    }

    private DisputeDetailView detail(DisputeRow r) {
        List<EvidenceSubmissionView> subs = new ArrayList<>();
        for (EvidenceRow e : disputes.evidenceOf(r.disputeNo)) {
            Map<String, String> f = e.fields == null ? Map.of() : JSON.readValue(e.fields, MAP);
            subs.add(new EvidenceSubmissionView(
                    e.submissionNo,
                    e.action,
                    e.status,
                    e.channelStatus,
                    e.failCode,
                    List.copyOf(new TreeMap<>(f).keySet()),
                    e.operatorId,
                    PaymentMappings.instant(e.createdAt)));
        }
        return new DisputeDetailView(view(r), draft(r), facts(r), r.acceptedBy, r.acceptApprovedBy, r.remark, subs);
    }

    /** 支付侧已知的举证事实（不含完整卡号与个人信息）。 */
    private Map<String, String> facts(DisputeRow r) {
        Map<String, String> m = new LinkedHashMap<>();
        PayTransactionRow t = txns.findByTxnNo(r.txnNo);
        m.put("parentOrderNo", r.parentOrderNo);
        m.put("channelChargeId", r.channelChargeId);
        if (t != null) {
            m.put("method", t.method);
            m.put("cardBrand", t.cardBrand);
            m.put("cardLast4", t.cardLast4);
            m.put(
                    "paidAt",
                    t.succeededAt == null
                            ? null
                            : PaymentMappings.instant(t.succeededAt).toString());
            m.put("paidAmount", t.amount == null ? null : t.amount.toPlainString() + " " + t.currency);
            m.put("refundedAmount", t.refundedAmount == null ? null : t.refundedAmount.toPlainString());
            cardCheckFacts(m, t);
        }
        return m;
    }

    /**
     * 卡校验结果（变更 iteration-5 #805）：AVS、CVC、3DS 与责任转移、渠道风险，规范化值与原始码；只放有值的键（历史尝试没有记录，不回填）。
     * 证据汇总（web-admin DisputeEvidenceAssembler）把 paymentFacts 原样写进 uncategorized_text，键名即发卡行看到的说明。
     */
    static void cardCheckFacts(Map<String, String> m, PayTransactionRow t) {
        if (t.cardChecksAt == null) {
            return;
        }
        putIf(m, "avsCheck", t.avsCheck);
        putIf(m, "avsAddressLine1", t.avsLine1Check);
        putIf(m, "avsPostalCode", t.avsPostalCheck);
        putIf(m, "avsRaw", t.avsRaw);
        putIf(m, "cvcCheck", t.cvcCheck);
        putIf(m, "cvcRaw", t.cvcRaw);
        putIf(m, "threeDSecure", t.threeDsResult);
        putIf(
                m,
                "threeDSecureLiabilityShift",
                t.threeDsLiabilityShift == null ? null : t.threeDsLiabilityShift.toString());
        putIf(m, "threeDSecureVersion", t.threeDsVersion);
        putIf(m, "threeDSecureRaw", t.threeDsRaw);
        putIf(m, "riskLevel", t.channelRiskLevel);
        putIf(m, "riskScore", t.channelRiskScore == null ? null : t.channelRiskScore.toString());
    }

    private static void putIf(Map<String, String> m, String k, String v) {
        if (v != null && !v.isBlank()) {
            m.put(k, v);
        }
    }

    static DisputeView view(DisputeRow r) {
        return new DisputeView(
                r.disputeNo,
                r.payNo,
                r.txnNo,
                r.parentOrderNo,
                PaymentMappings.money(r.amount, r.currency),
                r.reason,
                r.status,
                r.channelStatus,
                PaymentMappings.instant(r.evidenceDueBy),
                r.evidenceDraft != null && !r.evidenceDraft.isBlank(),
                PaymentMappings.instant(r.evidenceSubmittedAt),
                r.acceptRequestedAt != null && r.acceptApprovedBy == null,
                r.assigneeId,
                PaymentMappings.instant(r.openedAt),
                PaymentMappings.instant(r.closedAt));
    }

    private static String truncate(String v, int max) {
        return v.length() > max ? v.substring(0, max) : v;
    }
}
