package com.yuanyuan.cs.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.CounterNoticeInput;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.CaseActionPolicy;
import com.yuanyuan.cs.domain.ComplaintRules;
import com.yuanyuan.cs.domain.NoticeRules;
import com.yuanyuan.cs.infrastructure.BindingMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.ComplaintRow;
import com.yuanyuan.cs.infrastructure.NoticeRow;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 管理后台客服工作台与赔付单（设计 §4 OpsCaseApi）。写操作的审计由 web-admin 在同一事务记录（调用方用 TransactionTemplate 包住本接口与 AuditApi）。
 * 投诉判定（{@link ComplaintService}）、举报与侵权通知（{@link NoticeService}）迭代 5 切片 5D 实现；详情 actions 合并工单、投诉与通知动作，
 * 与各写操作同一套判定（CaseActionPolicy、ComplaintRules、NoticeRules）。
 */
@Service
class OpsCaseService implements OpsCaseApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CaseService cases;
    private final CompensationService comps;
    private final ComplaintService complaints;
    private final NoticeService notices;
    private final CaseQueries queries;
    private final BindingMapper bindings;
    private final QueueMapper queues;
    private final SlaPolicyMapper slas;
    private final IdGenerator ids;
    private final Clock clock;

    OpsCaseService(
            CaseService cases,
            CaseQueries queries,
            CompensationService comps,
            ComplaintService complaints,
            NoticeService notices,
            BindingMapper bindings,
            QueueMapper queues,
            SlaPolicyMapper slas,
            IdGenerator ids,
            Clock clock) {
        this.cases = cases;
        this.queries = queries;
        this.comps = comps;
        this.complaints = complaints;
        this.notices = notices;
        this.bindings = bindings;
        this.queues = queues;
        this.slas = slas;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public PageResult<CaseSummaryView> queue(CaseQueueQuery query) {
        return queries.queue(query == null ? new CaseQueueQuery(null, null, null, null, null, null, null) : query);
    }

    @Override
    public CaseDetailView detail(String caseNo) {
        CaseRow r = cases.require(caseNo);
        Instant now = cases.now();
        CaseStatus status = CaseStatus.valueOf(r.status);
        ComplaintRow complaint = CaseType.COMPLAINT.name().equals(r.type) ? complaints.find(caseNo) : null;
        NoticeRow notice = noticeOf(r);
        List<String> actions = NoticeRules.merge(
                CaseActionPolicy.opsActions(status, CsSupport.instant(r.resolvedAt), now),
                status,
                NoticeService.facts(notice),
                now);
        if (complaint != null) {
            actions.addAll(ComplaintRules.actions(status, complaint.ruling != null));
        }
        if (r.legalHold != null && r.legalHold == 1) {
            actions.add("RELEASE_LEGAL_HOLD");
        }
        return new CaseDetailView(
                CsSupport.summary(r),
                RequesterType.valueOf(r.requesterType),
                r.requesterId,
                r.sellerId,
                r.offerId == null || r.offerId == 0 ? null : r.offerId,
                r.resolutionCode,
                r.resolutionSummary,
                r.legalHold != null && r.legalHold == 1,
                cases.timeline(caseNo, false),
                complaints.view(r, complaint),
                NoticeService.view(notice),
                comps.byCase(caseNo),
                bindings.bindingsOf(caseNo),
                actions);
    }

    private NoticeRow noticeOf(CaseRow r) {
        return CaseType.REPORT.name().equals(r.type)
                        || CaseType.IP_NOTICE.name().equals(r.type)
                ? notices.find(r.caseNo)
                : null;
    }

    /** 已下架的通知不能通用结案 / 关闭（与详情 actions 同一判定）。 */
    private void requireGenericClose(String caseNo, String action) {
        CaseRow r = cases.require(caseNo);
        if (NoticeRules.blocksGenericClose(NoticeService.facts(noticeOf(r)))) {
            throw new BizException(
                    CsError.CS_CASE_STATE,
                    MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", action, r.status));
        }
    }

    @Override
    @Transactional
    public void assign(String caseNo, long assigneeId, long operatorId) {
        cases.assign(caseNo, assigneeId, operatorId);
    }

    @Override
    @Transactional
    public void transfer(String caseNo, String targetQueue, String reason, long operatorId) {
        cases.transfer(caseNo, targetQueue, reason, operatorId);
    }

    @Override
    @Transactional
    public void addNote(String caseNo, String content, String visibleTo, long operatorId) {
        cases.addNote(caseNo, content, visibleTo, operatorId);
    }

    @Override
    @Transactional
    public void changeStatus(String caseNo, CaseStatus target, long operatorId) {
        if (target == CaseStatus.CLOSED || target == CaseStatus.WAIT_REQUESTER) {
            requireGenericClose(caseNo, target.name());
        }
        cases.changeStatus(caseNo, target, operatorId);
    }

    @Override
    @Transactional
    public void resolve(String caseNo, String resolutionCode, String summary, long operatorId) {
        requireGenericClose(caseNo, "RESOLVE");
        cases.resolve(caseNo, resolutionCode, summary, operatorId);
    }

    @Override
    @Transactional
    public void reopen(String caseNo, String reason, long operatorId) {
        cases.reopen(caseNo, reason, operatorId);
    }

    @Override
    @Transactional
    public void linkOrder(String caseNo, String orderNo, String aftersaleNo, long operatorId) {
        cases.linkOrder(caseNo, orderNo, aftersaleNo, operatorId);
    }

    @Override
    @Transactional
    public void ruleComplaint(RuleComplaintCommand cmd) {
        complaints.rule(cmd);
    }

    @Override
    @Transactional
    public void reviewNotice(String caseNo, boolean complete, String reason, long operatorId) {
        notices.review(caseNo, complete, reason, operatorId);
    }

    @Override
    @Transactional
    public void takedown(String caseNo, List<Long> offerIds, long operatorId) {
        notices.takedown(caseNo, offerIds, operatorId);
    }

    @Override
    @Transactional
    public void recordCounterNotice(String caseNo, CounterNoticeInput input, long operatorId) {
        notices.counterNotice(caseNo, input, operatorId);
    }

    @Override
    @Transactional
    public void restoreOrUphold(String caseNo, boolean restore, String reason, long operatorId) {
        notices.restoreOrUphold(caseNo, restore, reason, operatorId);
    }

    @Override
    @Transactional
    public void markRightsHolderAction(String caseNo, String note, long operatorId) {
        notices.rightsHolderAction(caseNo, note, operatorId);
    }

    @Override
    public CounterContactView revealCounterContact(String caseNo) {
        cases.require(caseNo);
        return notices.counterContact(caseNo);
    }

    @Override
    @Transactional
    public void releaseLegalHold(String caseNo, String reason, long operatorId) {
        notices.releaseLegalHold(caseNo, reason, operatorId);
    }

    @Override
    @Transactional
    public String createCompensation(CreateCompensationCommand cmd) {
        return comps.create(cmd);
    }

    @Override
    @Transactional
    public void approveCompensation(
            String compensationNo, boolean approved, String comment, int approverMaxLevel, long operatorId) {
        comps.approve(compensationNo, approved, comment, approverMaxLevel, operatorId);
    }

    @Override
    @Transactional
    public void registerPayout(String compensationNo, String payoutRef, long operatorId) {
        comps.registerPayout(compensationNo, payoutRef, operatorId);
    }

    @Override
    public CompensationView getCompensation(String compensationNo) {
        return comps.get(compensationNo);
    }

    @Override
    public PageResult<CompensationView> listCompensations(CompensationQuery query) {
        return comps.list(
                query == null ? new CompensationQuery(null, null, null, null, null, null, null, null) : query);
    }

    @Override
    @Transactional
    public void saveQueue(QueueDto queue, long operatorId) {
        String code = CsSupport.require(queue.code(), "code", 32);
        String name = CsSupport.require(queue.name(), "name", 64);
        String mode = queue.assignMode() == null
                ? "MANUAL"
                : queue.assignMode().trim().toUpperCase();
        if (!List.of("ROUND_ROBIN", "LEAST_LOAD", "MANUAL").contains(mode)) {
            throw CsSupport.invalid(
                    "assignMode", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownAssignMode"));
        }
        queues.upsert(
                code,
                name,
                JSON.writeValueAsString(queue.caseTypes() == null ? List.of() : queue.caseTypes()),
                mode,
                JSON.writeValueAsString(queue.businessHours() == null ? java.util.Map.of() : queue.businessHours()),
                queue.enabled() ? "ACTIVE" : "DISABLED",
                CsSupport.ldt(clock.instant()));
    }

    @Override
    @Transactional
    public void saveSlaPolicy(SlaPolicyDto policy, long operatorId) {
        if (policy.priority() == null || policy.firstResponseMinutes() <= 0 || policy.resolveMinutes() <= 0) {
            throw CsSupport.invalid(
                    "policy", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.slaPolicyRequired"));
        }
        SlaPolicyRow r = new SlaPolicyRow();
        r.id = ids.nextId();
        r.queueCode = CsSupport.require(policy.code(), "code", 32);
        r.priority = policy.priority().name();
        r.channel = policy.channel() == null || policy.channel().isBlank()
                ? "*"
                : policy.channel().trim().toUpperCase();
        r.firstResponseMinutes = policy.firstResponseMinutes();
        r.resolveMinutes = policy.resolveMinutes();
        r.businessHoursOnly = policy.businessHoursOnly() ? 1 : 0;
        r.escalation = JSON.writeValueAsString(policy.escalation() == null ? List.of() : policy.escalation());
        r.updatedAt = CsSupport.ldt(clock.instant());
        slas.upsert(r);
    }

    @Override
    @Transactional
    public void saveApprovalRules(List<ApprovalRuleDto> rules, long operatorId) {
        comps.saveRules(rules, operatorId);
    }

    @Override
    public List<ApprovalRuleDto> listApprovalRules() {
        return comps.listRules();
    }
}
