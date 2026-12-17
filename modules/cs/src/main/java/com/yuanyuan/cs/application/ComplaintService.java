package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.instant;
import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.cs.api.BuyerCaseApi.CreateComplaintCommand;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.ComplaintTarget;
import com.yuanyuan.cs.api.ComplaintView;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.DispositionType;
import com.yuanyuan.cs.api.OpsCaseApi.RuleComplaintCommand;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.api.Ruling;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.domain.ComplaintRules;
import com.yuanyuan.cs.domain.ResolutionCode;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.ComplaintMapper;
import com.yuanyuan.cs.infrastructure.ComplaintRow;
import com.yuanyuan.events.cs.ComplaintRuled;
import com.yuanyuan.events.cs.Disposition;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.trade.api.OrderDetailView;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 投诉（设计 §3.2；迭代 5 切片 5D）：买家发起（订单归属经交易只读校验，同一订单同一原因已有未结投诉时返回已有工单）、坐席判定。
 * 判定在调用方事务内：先建赔付（COMPLAINT_RULING，走既有审批阈值；非安抚类型一律双人复核），再下架（商品 banOffers），写裁决、
 * 发 ComplaintRuled、结案（发 CaseResolved，买家收到结案邮件，裁决理由在服务单时间线可见）。
 */
@Service
class ComplaintService {

    /** 投诉证据的对象键前缀（买家经 web-buyer 预签名 PUT 上传；只为此前缀签名 GET，迭代 4 #121 的教训）。 */
    static final String EVIDENCE_PREFIX = "cs/complaint/";

    static final Duration EVIDENCE_URL_TTL = Duration.ofMinutes(10);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CaseService cases;
    private final CompensationService comps;
    private final ComplaintMapper complaints;
    private final CatalogAdminApi catalog;
    private final ApplicationEventPublisher publisher;
    private final ObjectProvider<ObjectStorage> storage;

    ComplaintService(
            CaseService cases,
            CompensationService comps,
            ComplaintMapper complaints,
            CatalogAdminApi catalog,
            ApplicationEventPublisher publisher,
            ObjectProvider<ObjectStorage> storage) {
        this.cases = cases;
        this.comps = comps;
        this.complaints = complaints;
        this.catalog = catalog;
        this.publisher = publisher;
        this.storage = storage;
    }

    static String evidencePrefix(long buyerId) {
        return EVIDENCE_PREFIX + buyerId + "/";
    }

    // ---------------------------------------------------------------- 买家发起

    /**
     * 买家投诉（按买家与 requestId 幂等）：校验对象、原因码、描述与证据，订单须属于该买家，投诉商品时须指定且在该订单里。同一订单同一原因
     * 已有未结的投诉时返回那张工单；否则建投诉工单（优先级按原因定）并记投诉详情。返回工单摘要。
     */
    CaseSummaryView create(CreateComplaintCommand cmd) {
        String requestId = CsSupport.require(cmd.requestId(), "requestId", 64);
        String orderNo = CsSupport.require(cmd.orderNo(), "orderNo", 32);
        if (cmd.target() == null) {
            throw CsSupport.invalid(
                    "target", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.fieldRequired", "target"));
        }
        String reason = CsSupport.require(cmd.reasonCode(), "reasonCode", 32).toUpperCase(Locale.ROOT);
        if (!ComplaintRules.REASONS.contains(reason)) {
            throw CsSupport.invalid(
                    "reasonCode",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownComplaintReason"));
        }
        String description = CsSupport.require(cmd.description(), "description", 2000);
        List<String> evidence = evidence(cmd.buyerId(), cmd.evidenceFileKeys());
        OrderDetailView order = cases.ownedOrder(cmd.buyerId(), orderNo);
        Long offerId = cmd.offerId();
        if (cmd.target() == ComplaintTarget.OFFER && offerId == null) {
            throw CsSupport.invalid(
                    "offerId", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.fieldRequired", "offerId"));
        }
        if (offerId != null && order.lines().stream().noneMatch(l -> l.offerId() == offerId)) {
            throw CsSupport.invalid(
                    "offerId", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.offerNotInOrder"));
        }
        String existing = complaints.openCaseFor(cmd.buyerId(), orderNo, reason);
        if (existing != null) {
            return CsSupport.summary(cases.require(existing));
        }
        CaseService.Opened o = cases.open(new CaseService.OpenSpec(
                "CMP:" + Hashes.sha256Hex(cmd.buyerId() + ":" + requestId).substring(0, 56),
                CaseType.COMPLAINT,
                reason,
                CaseChannel.WEB,
                "",
                "",
                RequesterType.BUYER,
                cmd.buyerId(),
                orderNo,
                order.parentOrderNo(),
                null,
                order.sellerId(),
                ComplaintRules.priority(reason),
                "COMPLAINT",
                subject(orderNo, reason, SiteContext.chinaSite()),
                description,
                CaseVisibility.ALL,
                offerId == null ? 0L : offerId));
        if (o.created()) {
            ComplaintRow p = new ComplaintRow();
            p.caseNo = o.row().caseNo;
            p.targetType = cmd.target().name();
            p.reasonCode = reason;
            p.description = description;
            p.evidence = evidence.isEmpty() ? null : JSON.writeValueAsString(evidence);
            p.createdAt = ldt(cases.now());
            p.updatedAt = p.createdAt;
            complaints.insertIgnore(p);
        }
        return CsSupport.summary(o.row());
    }

    /** 证据键：最多 9 个，必须是该买家前缀下由 web-buyer 签发的键（防止提交任意对象键再借后台签名读取）。 */
    static List<String> evidence(long buyerId, List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(new LinkedHashSet<>(
                keys.stream().filter(Objects::nonNull).map(String::trim).toList()));
        if (out.size() > ComplaintRules.MAX_EVIDENCE) {
            throw CsSupport.invalid(
                    "evidenceFileKeys", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.tooManyEvidence"));
        }
        String prefix = evidencePrefix(buyerId);
        for (String k : out) {
            if (!k.startsWith(prefix) || k.contains("..") || k.length() > 255) {
                throw CsSupport.invalid(
                        "evidenceFileKeys",
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.evidenceKeyInvalid"));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 判定

    /**
     * 投诉判定（按 requestId 幂等；已判定的再判报状态错误）：校验判定结果、理由与处置组合，依次执行附带的赔付（建赔付单）、下架
     * （全部失败报 CS_TAKEDOWN_FAILED，部分失败记内部备注）与建议处罚，记判定与处置结果（条件更新，冲突报 COMMON_CONFLICT）。
     * 时间线写一条买家可见的判定说明，发 ComplaintRuled，再按判定结果把工单解决。
     */
    void rule(RuleComplaintCommand cmd) {
        String requestId = CsSupport.require(cmd.requestId(), "requestId", 64);
        CaseRow c = cases.require(cmd.caseNo());
        ComplaintRow p = requireComplaint(c);
        if (replayed(c, p, requestId)) {
            return;
        }
        RuleInput in = validateRule(c, cmd);
        String reason = in.reason();
        List<Long> takedowns = in.takedowns();
        boolean penalty = in.penalty();
        Instant now = cases.now();
        List<Disposition> dispositions = executeDispositions(c, cmd, in, now);
        recordRuling(p, cmd, reason, dispositions, requestId, now);
        announceRuling(c, cmd, reason, dispositions, penalty, now);
        ResolutionCode code = ComplaintRules.resolution(cmd.ruling(), cmd.compensation() != null, !takedowns.isEmpty());
        // 赔付建单与下架不改工单行，重读以拿到最新 version
        CaseRow fresh = cases.require(c.caseNo);
        cases.resolveVia(
                fresh, code, reason.length() > 500 ? reason.substring(0, 500) : reason, "AGENT", cmd.operatorId(), now);
    }

    /** 判定的已校验输入：理由、去重后的下架商品、是否附建议处罚。 */
    private record RuleInput(String reason, List<Long> takedowns, boolean penalty) {}

    /** 已判定的投诉：同一 requestId 视为幂等重放返回 true，否则报状态错误；未判定返回 false。 */
    private static boolean replayed(CaseRow c, ComplaintRow p, String requestId) {
        if (p.ruling != null) {
            if (requestId.equals(p.rulingRequestId)) {
                return true; // 幂等重放
            }
            throw new BizException(
                    CsError.CS_CASE_STATE,
                    MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", "RULE", c.status));
        }
        return false;
    }

    /** 校验工单状态、判定结果、理由与处置组合。 */
    private static RuleInput validateRule(CaseRow c, RuleComplaintCommand cmd) {
        ComplaintRules.requireRule(CaseStatus.valueOf(c.status), false);
        if (cmd.ruling() == null) {
            throw CsSupport.invalid(
                    "ruling", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.fieldRequired", "ruling"));
        }
        String reason = CsSupport.require(cmd.reason(), "reason", 2000);
        List<Long> takedowns = cmd.takedownOfferIds() == null
                ? List.of()
                : cmd.takedownOfferIds().stream()
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        boolean penalty =
                cmd.suggestedPenalty() != null && cmd.suggestedPenalty().isPositive();
        String bad =
                ComplaintRules.invalidDispositions(cmd.ruling(), takedowns.size(), cmd.compensation() != null, penalty);
        if (bad != null) {
            throw CsSupport.invalid("dispositions", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, bad));
        }
        return new RuleInput(reason, takedowns, penalty);
    }

    /** 依次执行附带的处置：赔付建单、下架（全部失败报错，部分失败记内部备注）、建议处罚；返回处置清单。 */
    private List<Disposition> executeDispositions(CaseRow c, RuleComplaintCommand cmd, RuleInput in, Instant now) {
        String reason = in.reason();
        List<Long> takedowns = in.takedowns();
        boolean penalty = in.penalty();
        List<Disposition> dispositions = new ArrayList<>();
        if (cmd.compensation() != null) {
            dispositions.add(
                    new Disposition(DispositionType.COMPENSATION.name(), comps.create(compensation(c, cmd, reason))));
        }
        if (!takedowns.isEmpty()) {
            BatchResult r = catalog.banOffers(takedowns, "COMPLAINT:" + c.caseNo, cmd.operatorId());
            if (r.succeeded().isEmpty()) {
                throw new BizException(CsError.CS_TAKEDOWN_FAILED);
            }
            r.succeeded()
                    .forEach(id ->
                            dispositions.add(new Disposition(DispositionType.TAKEDOWN.name(), String.valueOf(id))));
            if (!r.failed().isEmpty()) {
                cases.timeline(
                        c.caseNo,
                        null,
                        "NOTE",
                        null,
                        null,
                        "AGENT",
                        cmd.operatorId(),
                        "Not taken down (already banned or missing): "
                                + r.failed().keySet(),
                        null,
                        CaseVisibility.INTERNAL,
                        now);
            }
        }
        if (penalty) {
            dispositions.add(new Disposition(
                    DispositionType.PENALTY_SUGGESTED.name(),
                    cmd.suggestedPenalty().toPlainString()));
        }
        return dispositions;
    }

    /** 记判定与处置结果（条件更新，影响 0 行报 COMMON_CONFLICT）。 */
    private void recordRuling(
            ComplaintRow p,
            RuleComplaintCommand cmd,
            String reason,
            List<Disposition> dispositions,
            String requestId,
            Instant now) {
        p.ruling = cmd.ruling().name();
        p.rulingReason = reason;
        p.dispositions = JSON.writeValueAsString(dispositions.stream()
                .map(d -> Map.of("type", d.type(), "refNo", d.refNo()))
                .toList());
        p.rulingRequestId = requestId;
        p.ruledBy = cmd.operatorId();
        p.ruledAt = ldt(now);
        p.updatedAt = p.ruledAt;
        if (complaints.rule(p) == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
    }

    /** 时间线写买家可见的判定说明，并发 ComplaintRuled。 */
    private void announceRuling(
            CaseRow c,
            RuleComplaintCommand cmd,
            String reason,
            List<Disposition> dispositions,
            boolean penalty,
            Instant now) {
        cases.timeline(
                c.caseNo,
                null,
                "RULED",
                null,
                null,
                "AGENT",
                cmd.operatorId(),
                (cmd.ruling() == Ruling.REJECT ? "We could not support this complaint: " : "We upheld this complaint: ")
                        + reason,
                null,
                CaseVisibility.ALL,
                now);
        publisher.publishEvent(new ComplaintRuled(
                DomainEvent.newEventId(),
                c.caseNo,
                now,
                c.caseNo,
                c.sellerId == null ? 0 : c.sellerId,
                c.offerId == null || c.offerId == 0 ? null : c.offerId,
                cmd.ruling().name(),
                List.copyOf(dispositions),
                penalty ? cmd.suggestedPenalty() : null,
                c.bizCode));
    }

    /** 赔付参数由服务端补齐：来源 COMPLAINT_RULING、来源单号与工单号取工单、买家取工单请求方；出资方缺省平台。 */
    private static CreateCompensationCommand compensation(CaseRow c, RuleComplaintCommand cmd, String reason) {
        CreateCompensationCommand x = cmd.compensation();
        CompensationBearer bearer = x.bearer() == null ? CompensationBearer.PLATFORM : x.bearer();
        Money amount = x.amount();
        if (amount == null && x.baseAmount() != null && x.multiple() != null) {
            amount = x.baseAmount().times(x.multiple());
        }
        String why = x.reason() == null || x.reason().isBlank() ? reason : x.reason();
        return new CreateCompensationCommand(
                cmd.requestId(),
                CompensationSource.COMPLAINT_RULING,
                c.caseNo,
                c.caseNo,
                c.orderNo,
                c.requesterId,
                bearer == CompensationBearer.SELLER ? (c.sellerId == null ? 0 : c.sellerId) : 0,
                bearer,
                x.type() == null ? CompensationType.OTHER : x.type(),
                x.baseAmount(),
                x.multiple(),
                amount,
                x.payoutMethod() == null ? PayoutMethod.COUPON : x.payoutMethod(),
                why.length() > 500 ? why.substring(0, 500) : why,
                cmd.operatorId());
    }

    // ---------------------------------------------------------------- 查询

    ComplaintRow find(String caseNo) {
        return complaints.findByNo(caseNo);
    }

    private ComplaintRow requireComplaint(CaseRow c) {
        ComplaintRow p = CaseType.COMPLAINT.name().equals(c.type) ? complaints.findByNo(c.caseNo) : null;
        if (p == null) {
            throw new BizException(
                    CsError.CS_CASE_STATE,
                    MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", "RULE", c.type));
        }
        return p;
    }

    ComplaintView view(CaseRow c, ComplaintRow p) {
        if (p == null) {
            return null;
        }
        List<String> keys =
                p.evidence == null ? List.of() : JSON.readValue(p.evidence, new TypeReference<List<String>>() {});
        List<Map<String, String>> ds = p.dispositions == null
                ? List.of()
                : JSON.readValue(p.dispositions, new TypeReference<List<Map<String, String>>>() {});
        return new ComplaintView(
                ComplaintTarget.valueOf(p.targetType),
                c.offerId == null || c.offerId == 0 ? null : c.offerId,
                p.reasonCode,
                p.description,
                keys.stream().map(this::evidenceUrl).filter(Objects::nonNull).toList(),
                p.ruling == null ? null : Ruling.valueOf(p.ruling),
                p.rulingReason,
                ds.stream().map(d -> d.get("type") + ":" + d.get("refNo")).toList(),
                p.appealStatus,
                instant(p.ruledAt));
    }

    /** 只为 cs/complaint/ 前缀签名（调用方已做访问控制）；未配置对象存储时原样返回键。 */
    String evidenceUrl(String key) {
        if (key == null || !key.startsWith(EVIDENCE_PREFIX) || key.contains("..")) {
            return null;
        }
        ObjectStorage st = storage.getIfAvailable();
        return st == null ? key : st.presignGet(key, EVIDENCE_URL_TTL).url();
    }

    /** 投诉工单主题，买家在“我的客服工单”里看到；按站点语言（中国站中文，cn-#76）。 */
    static String subject(String orderNo, String reason, boolean cn) {
        if (!cn) {
            return "Complaint about order " + orderNo + " ("
                    + reason.toLowerCase(Locale.ROOT).replace('_', ' ') + ")";
        }
        String name = switch (reason) {
            case "QUALITY" -> "质量问题";
            case "COUNTERFEIT" -> "假冒伪劣";
            case "NOT_AS_DESCRIBED" -> "与描述不符";
            case "DELIVERY" -> "配送问题";
            case "SERVICE_ATTITUDE" -> "服务态度";
            case "SAFETY" -> "安全隐患";
            default -> "其他";
        };
        return "投诉订单 " + orderNo + "（" + name + "）";
    }
}
