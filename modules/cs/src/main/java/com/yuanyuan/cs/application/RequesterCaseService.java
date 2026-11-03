package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.instant;
import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.domain.CaseActionPolicy;
import com.yuanyuan.cs.domain.CaseTransitions;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.domain.ResolutionCode;
import com.yuanyuan.cs.infrastructure.CaseEventMapper;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import java.time.Instant;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 请求方一侧的工单操作（从 CaseService 拆出；设计 §2 迁移表、§6 结案后 7 天窗口）：买家站内或外部工具消息回复（WAIT_REQUESTER 恢复、
 * 结案后回复即重开）、撤回（按合法迁移经 RESOLVED 关闭，不发结案邮件事件）、评价、外部工具关闭会话结案与坐席外部回复、自动关单任务。
 * 迁移与时间线经 {@link CaseService}，展示与执行共用 CaseActionPolicy。写操作在调用方事务内执行。
 */
@Component
class RequesterCaseService {

    private final CaseService cases;
    private final CaseMapper rows;
    private final CaseEventMapper events;
    private final ApplicationEventPublisher publisher;

    RequesterCaseService(
            CaseService cases, CaseMapper rows, CaseEventMapper events, ApplicationEventPublisher publisher) {
        this.cases = cases;
        this.rows = rows;
        this.events = events;
        this.publisher = publisher;
    }

    /** 请求方回复（买家站内或外部工具消息）：WAIT_REQUESTER → ASSIGNED；结案 7 天内回复即重开。返回 false 表示 requestId 重复。 */
    @Transactional
    boolean requesterReply(
            CaseRow r,
            String requestId,
            String content,
            String actorType,
            long actorId,
            String conversationRef,
            boolean strict) {
        Instant now = cases.now();
        CaseStatus s = CaseStatus.valueOf(r.status);
        if (requestId != null && events.countRequest(r.caseNo, requestId) > 0) {
            return false;
        }
        boolean allowed = CaseActionPolicy.buyerActions(s, instant(r.resolvedAt), r.satisfaction != null, now)
                .contains("REPLY");
        if (strict) {
            CaseActionPolicy.requireBuyer("REPLY", s, instant(r.resolvedAt), r.satisfaction != null, now);
        } else if (!allowed) {
            // 外部工具里的消息到达已关闭工单：只记时间线，不改状态（外部工具会话可能比工单活得久）
            cases.timeline(
                    r.caseNo,
                    requestId,
                    "REQUESTER_REPLY",
                    null,
                    null,
                    actorType,
                    actorId,
                    content,
                    conversationRef,
                    CaseVisibility.INTERNAL,
                    now);
            return false;
        }
        long id = cases.timeline(
                r.caseNo,
                requestId,
                "REQUESTER_REPLY",
                null,
                null,
                actorType,
                actorId,
                content,
                conversationRef,
                CaseVisibility.ALL,
                now);
        if (id == 0) {
            return false;
        }
        if (s == CaseStatus.WAIT_REQUESTER) {
            cases.move(r, CaseStatus.ASSIGNED, now);
            cases.save(r, now);
            cases.timeline(
                    r.caseNo,
                    null,
                    "STATUS_CHANGED",
                    s.name(),
                    r.status,
                    "SYSTEM",
                    0,
                    null,
                    null,
                    CaseVisibility.INTERNAL,
                    now);
        } else if (s == CaseStatus.RESOLVED) {
            cases.reopenInternal(r, actorType, actorId, "Requester replied after resolution", now);
        }
        return true;
    }

    /** 买家撤回：按合法迁移走到 CLOSED（经 RESOLVED 时结案码 WITHDRAWN，不发 CaseResolved 邮件事件，变更 #129）。 */
    @Transactional
    void withdraw(CaseRow r, String requestId, long buyerId) {
        Instant now = cases.now();
        if (requestId != null && events.countRequest(r.caseNo, requestId) > 0) {
            return;
        }
        CaseStatus from = CaseStatus.valueOf(r.status);
        CaseActionPolicy.requireBuyer("WITHDRAW", from, instant(r.resolvedAt), r.satisfaction != null, now);
        // 优先经 RESOLVED 关闭（撤回即结案），不能经 RESOLVED 时（NEW、WAIT_REQUESTER）直接关闭
        List<CaseStatus> viaResolved = new java.util.ArrayList<>(CaseTransitions.pathTo(from, CaseStatus.RESOLVED));
        List<CaseStatus> path = CaseTransitions.canMoveTo(from, CaseStatus.CLOSED) || viaResolved.isEmpty()
                ? CaseTransitions.pathTo(from, CaseStatus.CLOSED)
                : viaResolved;
        if (path == viaResolved) {
            viaResolved.add(CaseStatus.CLOSED);
        }
        for (CaseStatus step : path) {
            if (step == CaseStatus.RESOLVED) {
                r.resolvedAt = ldt(now);
            }
            cases.move(r, step, now);
        }
        r.resolutionCode = ResolutionCode.WITHDRAWN.name();
        if (r.resolvedAt == null) {
            r.resolvedAt = ldt(now);
        }
        cases.save(r, now);
        cases.timeline(
                r.caseNo,
                requestId,
                "STATUS_CHANGED",
                from.name(),
                r.status,
                "BUYER",
                buyerId,
                "Withdrawn by requester",
                null,
                CaseVisibility.ALL,
                now);
    }

    @Transactional
    void rate(CaseRow r, long buyerId, int score, String comment) {
        Instant now = cases.now();
        CaseActionPolicy.requireBuyer(
                "RATE", CaseStatus.valueOf(r.status), instant(r.resolvedAt), r.satisfaction != null, now);
        if (score < 1 || score > 5) {
            throw CsSupport.invalid("score", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.scoreRange"));
        }
        r.satisfaction = score;
        r.satisfactionComment = CsSupport.optional(comment, "comment", 500);
        r.satisfactionAt = ldt(now);
        cases.save(r, now);
        cases.timeline(
                r.caseNo,
                null,
                "RATED",
                null,
                null,
                "BUYER",
                buyerId,
                String.valueOf(score),
                null,
                CaseVisibility.INTERNAL,
                now);
    }

    /** 外部工具关闭会话：按合法迁移走到 RESOLVED（结案码 ANSWERED）；已结案或已关闭时忽略。 */
    @Transactional
    boolean resolveExternally(CaseRow r, String conversationRef) {
        CaseStatus from = CaseStatus.valueOf(r.status);
        List<CaseStatus> path = CaseTransitions.pathTo(from, CaseStatus.RESOLVED);
        if (!CaseTransitions.isOpen(from) || path.isEmpty()) {
            return false;
        }
        Instant now = cases.now();
        for (CaseStatus step : path.subList(0, path.size() - 1)) {
            cases.move(r, step, now);
        }
        cases.resolveInternal(r, ResolutionCode.ANSWERED, null, "SYSTEM", 0, now);
        return true;
    }

    /** 外部会话事件：首次坐席回复记首次响应（不发站内回复邮件——回复已由外部工具发出）。 */
    @Transactional
    void agentRepliedExternally(CaseRow r, String conversationRef) {
        Instant now = cases.now();
        cases.timeline(
                r.caseNo,
                null,
                "CONVERSATION_LINKED",
                null,
                null,
                "AGENT",
                0,
                "Agent replied in support tool",
                conversationRef,
                CaseVisibility.INTERNAL,
                now);
        if (r.firstRespondedAt == null) {
            r.firstRespondedAt = ldt(now);
            r.slaFirstResponseAt = null;
            cases.save(r, now);
        }
    }

    /** 自动关单（CaseAutoCloseJob）：RESOLVED 满 7 天 → CLOSED；WAIT_REQUESTER 7 天无回复 → CLOSED（NO_RESPONSE）。 */
    @Transactional
    boolean autoClose(CaseRow r) {
        CaseStatus from = CaseStatus.valueOf(r.status);
        if (!CaseTransitions.canMoveTo(from, CaseStatus.CLOSED)) {
            return false;
        }
        Instant now = cases.now();
        if (from == CaseStatus.WAIT_REQUESTER) {
            r.resolutionCode = ResolutionCode.NO_RESPONSE.name();
            r.resolvedAt = ldt(now);
        }
        cases.move(r, CaseStatus.CLOSED, now);
        if (rows.updateGuarded(CaseService.stamp(r, now)) == 0) {
            return false;
        }
        cases.timeline(
                r.caseNo,
                null,
                "STATUS_CHANGED",
                from.name(),
                CaseStatus.CLOSED.name(),
                "SYSTEM",
                0,
                null,
                null,
                CaseVisibility.ALL,
                now);
        if (from == CaseStatus.WAIT_REQUESTER) {
            publisher.publishEvent(cases.resolvedEvent(r, now));
        }
        return true;
    }
}
