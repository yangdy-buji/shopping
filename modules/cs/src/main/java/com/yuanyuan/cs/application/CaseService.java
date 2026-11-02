package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.blankToEmpty;
import static com.yuanyuan.cs.application.CsSupport.instant;
import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.OpsCaseApi.CaseQueueQuery;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.CaseActionPolicy;
import com.yuanyuan.cs.domain.CaseTransitions;
import com.yuanyuan.cs.infrastructure.CaseEventMapper;
import com.yuanyuan.cs.infrastructure.CaseEventRow;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyRow;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CaseResolved;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 客服工单（设计 §2、§3.1、§6）：建单（INSERT IGNORE 按 request_id 幂等）、时间线、状态迁移与处理时限字段、结案与重开。
 * 处理时限只维护基础字段（建单时按 sla_policy 计算首次响应与解决截止；WAIT_REQUESTER 暂停、恢复时顺延；首次对请求方可见的回复记首次响应），
 * 超时扫描升级与分派统计属削减线 4（变更 #130）。所有写操作在调用方事务内执行，事件与业务同事务发布。
 */
@Service
class CaseService {

    static final Set<String> RESOLUTION_CODES = Set.of(
            "ANSWERED",
            "ORDER_CHANGED",
            "VIA_AFTERSALE",
            "COMPENSATED",
            "REJECTED",
            "DUPLICATE",
            "NO_RESPONSE",
            "WITHDRAWN");
    static final Set<String> VISIBILITY = Set.of("INTERNAL", "REQUESTER", "SELLER", "ALL");

    private final CaseMapper cases;
    private final CaseEventMapper events;
    private final SlaPolicyMapper slas;
    private final QueueMapper queues;
    private final BuyerOrderApi orders;
    private final ApplicationEventPublisher publisher;
    private final IdGenerator ids;
    private final Clock clock;

    CaseService(
            CaseMapper cases,
            CaseEventMapper events,
            SlaPolicyMapper slas,
            QueueMapper queues,
            BuyerOrderApi orders,
            ApplicationEventPublisher publisher,
            IdGenerator ids,
            Clock clock) {
        this.cases = cases;
        this.events = events;
        this.slas = slas;
        this.queues = queues;
        this.orders = orders;
        this.publisher = publisher;
        this.ids = ids;
        this.clock = clock;
    }

    /** 建单规格。 */
    record OpenSpec(
            String requestId,
            CaseType type,
            String subType,
            CaseChannel channel,
            String sourceType,
            String sourceNo,
            RequesterType requesterType,
            long requesterId,
            String orderNo,
            String parentOrderNo,
            String aftersaleNo,
            long sellerId,
            Priority priority,
            String queueCode,
            String subject,
            String firstMessage,
            String firstMessageVisibleTo) {}

    /** 建单结果：created = false 表示幂等命中已有工单。 */
    record Opened(CaseRow row, boolean created) {}

    Instant now() {
        return clock.instant();
    }

    // ---------------------------------------------------------------- 建单

    @Transactional
    Opened open(OpenSpec s) {
        CaseRow existing = cases.findByRequest(s.requestId());
        if (existing != null) {
            return new Opened(existing, false);
        }
        Instant now = now();
        String queue = s.queueCode();
        if (queues.countActive(queue) == 0) {
            queue = "GENERAL";
        }
        CaseRow r = new CaseRow();
        r.id = ids.nextId();
        r.caseNo = "CS" + r.id;
        r.requestId = s.requestId();
        r.type = s.type().name();
        r.subType = blankToEmpty(s.subType());
        r.channel = s.channel().name();
        r.sourceType = blankToEmpty(s.sourceType());
        r.sourceNo = blankToEmpty(s.sourceNo());
        r.requesterType = s.requesterType().name();
        r.requesterId = s.requesterId();
        r.orderNo = blankToEmpty(s.orderNo());
        r.parentOrderNo = blankToEmpty(s.parentOrderNo());
        r.aftersaleNo = blankToEmpty(s.aftersaleNo());
        r.offerId = 0L;
        r.sellerId = s.sellerId();
        r.priority = (s.priority() == null ? Priority.P3 : s.priority()).name();
        r.queueCode = queue;
        r.status = CaseStatus.NEW.name();
        r.subject = s.subject().length() > 255 ? s.subject().substring(0, 255) : s.subject();
        SlaPolicyRow sla = sla(queue, r.priority, r.channel);
        if (sla != null) {
            r.slaFirstResponseAt = ldt(now.plus(Duration.ofMinutes(sla.firstResponseMinutes)));
            r.slaResolveAt = ldt(now.plus(Duration.ofMinutes(sla.resolveMinutes)));
        }
        r.createdAt = ldt(now);
        r.updatedAt = r.createdAt;
        if (cases.insertIgnore(r) == 0) {
            return new Opened(cases.findByRequest(s.requestId()), false);
        }
        r.reopenCount = 0;
        r.version = 0;
        String actorType =
                s.requesterType() == RequesterType.BUYER && s.channel() != CaseChannel.SYSTEM ? "BUYER" : "SYSTEM";
        long actorId = "BUYER".equals(actorType) ? s.requesterId() : 0;
        timeline(r.caseNo, null, "CREATED", null, CaseStatus.NEW.name(), actorType, actorId, null, null, "ALL", now);
        if (s.firstMessage() != null && !s.firstMessage().isBlank()) {
            timeline(
                    r.caseNo,
                    null,
                    "REQUESTER_REPLY",
                    null,
                    null,
                    actorType,
                    actorId,
                    s.firstMessage(),
                    null,
                    s.firstMessageVisibleTo() == null ? "ALL" : s.firstMessageVisibleTo(),
                    now);
        }
        publisher.publishEvent(new CaseCreated(
                DomainEvent.newEventId(),
                r.caseNo,
                now,
                r.caseNo,
                r.type,
                r.subType,
                r.channel,
                r.requesterType,
                r.requesterId,
                r.orderNo,
                r.sellerId,
                r.priority));
        return new Opened(r, true);
    }

    private SlaPolicyRow sla(String queue, String priority, String channel) {
        List<SlaPolicyRow> m = slas.match(queue, priority, channel);
        if (m.isEmpty() && !"P3".equals(priority)) {
            m = slas.match(queue, "P3", channel);
        }
        return m.isEmpty() ? null : m.getFirst();
    }

    /** 校验订单属于买家（交易只读），返回订单详情（sellerId、父单号）。不属于时 CS_ORDER_NOT_OWNED。 */
    OrderDetailView ownedOrder(long buyerId, String orderNo) {
        try {
            OrderDetailView d = orders.detail(buyerId, orderNo);
            if (d == null) {
                throw new BizException(CsError.CS_ORDER_NOT_OWNED);
            }
            return d;
        } catch (BizException e) {
            if (e.code().startsWith("CS_")) {
                throw e;
            }
            throw new BizException(CsError.CS_ORDER_NOT_OWNED);
        }
    }

    // ---------------------------------------------------------------- 查询

    CaseRow require(String caseNo) {
        CaseRow r = caseNo == null ? null : cases.findByNo(caseNo);
        if (r == null) {
            throw new BizException(CsError.CS_CASE_NOT_FOUND);
        }
        return r;
    }

    CaseRow requireOwned(long buyerId, String caseNo) {
        CaseRow r = require(caseNo);
        if (!RequesterType.BUYER.name().equals(r.requesterType) || r.requesterId != buyerId) {
            throw new BizException(CsError.CS_CASE_NOT_FOUND);
        }
        return r;
    }

    List<CaseEventView> timeline(String caseNo, boolean requesterOnly) {
        return events.timeline(caseNo).stream()
                .filter(e -> !requesterOnly || CsSupport.visibleToRequester(e.visibleTo))
                .map(CsSupport::event)
                .toList();
    }

    PageResult<CaseSummaryView> listByRequester(
            long buyerId, List<CaseStatus> statuses, CaseType type, PageQuery page) {
        QueryWrapper<CaseRow> w = new QueryWrapper<CaseRow>()
                .eq("requester_type", RequesterType.BUYER.name())
                .eq("requester_id", buyerId)
                .in(statuses != null && !statuses.isEmpty(), "status", names(statuses))
                .eq(type != null, "`type`", type == null ? null : type.name());
        long total = cases.selectCount(w);
        List<CaseRow> rows =
                cases.selectList(w.orderByDesc("created_at").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(CsSupport::summary).toList(), total, page);
    }

    /** 统一队列：按首次响应截止（未响应时）或解决截止升序（越临近越靠前），无截止的排最后。 */
    PageResult<CaseSummaryView> queue(CaseQueueQuery q) {
        PageQuery page = q.page() == null ? new PageQuery(1, 20) : q.page();
        LocalDateTime now = ldt(now());
        QueryWrapper<CaseRow> w = new QueryWrapper<CaseRow>()
                .eq(q.queue() != null && !q.queue().isBlank(), "queue_code", q.queue())
                .in(q.types() != null && !q.types().isEmpty(), "`type`", names(q.types()))
                .in(q.statuses() != null && !q.statuses().isEmpty(), "status", names(q.statuses()))
                .eq(q.assigneeId() != null, "assignee_id", q.assigneeId());
        if (q.statuses() == null || q.statuses().isEmpty()) {
            w.notIn("status", List.of(CaseStatus.CLOSED.name()));
        }
        String deadline = "COALESCE(sla_first_response_at, sla_resolve_at)";
        if ("BREACHED".equals(q.sla())) {
            w.apply(deadline + " < {0}", now);
        } else if ("BREACHING".equals(q.sla())) {
            w.apply(deadline + " >= {0} AND " + deadline + " < {1}", now, now.plusHours(2));
        }
        if (q.keyword() != null && !q.keyword().isBlank()) {
            String k = q.keyword().trim();
            w.and(x -> x.eq("case_no", k)
                    .or()
                    .eq("order_no", k)
                    .or()
                    .eq("aftersale_no", k)
                    .or()
                    .like("subject", k));
        }
        long total = cases.selectCount(w);
        List<CaseRow> rows = cases.selectList(w.last("ORDER BY " + deadline + " IS NULL, " + deadline
                + ", created_at LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(CsSupport::summary).toList(), total, page);
    }

    private static List<String> names(List<? extends Enum<?>> values) {
        return values == null ? List.of() : values.stream().map(Enum::name).toList();
    }

    // ---------------------------------------------------------------- 坐席操作

    @Transactional
    void assign(String caseNo, long assigneeId, long operatorId) {
        CaseRow r = require(caseNo);
        CaseStatus from = CaseStatus.valueOf(r.status);
        CaseActionPolicy.requireOps("ASSIGN", from, instant(r.resolvedAt), now());
        Instant now = now();
        r.assigneeId = assigneeId;
        move(r, CaseStatus.ASSIGNED, now);
        save(r, now);
        timeline(
                caseNo,
                null,
                "ASSIGNED",
                from.name(),
                r.status,
                "AGENT",
                operatorId,
                "assignee=" + assigneeId,
                null,
                "INTERNAL",
                now);
    }

    @Transactional
    void transfer(String caseNo, String targetQueue, String reason, long operatorId) {
        CaseRow r = require(caseNo);
        CaseActionPolicy.requireOps("TRANSFER", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now());
        String q = CsSupport.require(targetQueue, "targetQueue", 32);
        if (queues.countActive(q) == 0) {
            throw CsSupport.invalid("targetQueue", "Unknown queue.");
        }
        Instant now = now();
        String from = r.queueCode;
        r.queueCode = q;
        r.assigneeId = null;
        save(r, now);
        timeline(
                caseNo,
                null,
                "TRANSFERRED",
                null,
                null,
                "AGENT",
                operatorId,
                from + " -> " + q + (reason == null || reason.isBlank() ? "" : ": " + trim(reason, 500)),
                null,
                "INTERNAL",
                now);
    }

    /**
     * 备注或回复：visibleTo = INTERNAL / SELLER 为内部备注；REQUESTER / ALL 为对请求方可见的回复（记首次响应、发 CaseReplied 通知请求方）。
     */
    @Transactional
    void addNote(String caseNo, String content, String visibleTo, long operatorId) {
        CaseRow r = require(caseNo);
        String vis = visibleTo == null || visibleTo.isBlank()
                ? "INTERNAL"
                : visibleTo.trim().toUpperCase();
        if (!VISIBILITY.contains(vis)) {
            throw CsSupport.invalid("visibleTo", "visibleTo must be INTERNAL, REQUESTER, SELLER or ALL.");
        }
        boolean reply = CsSupport.visibleToRequester(vis);
        CaseStatus status = CaseStatus.valueOf(r.status);
        Instant now = now();
        CaseActionPolicy.requireOps(reply ? "REPLY" : "NOTE", status, instant(r.resolvedAt), now);
        String text = CsSupport.require(content, "content", 2000);
        long eventId =
                timeline(caseNo, null, reply ? "REPLY" : "NOTE", null, null, "AGENT", operatorId, text, null, vis, now);
        if (reply) {
            if (r.firstRespondedAt == null) {
                r.firstRespondedAt = ldt(now);
                r.slaFirstResponseAt = null;
                save(r, now);
            }
            publisher.publishEvent(new CaseReplied(
                    DomainEvent.newEventId(), caseNo, now, caseNo, r.requesterType, r.requesterId, r.channel, eventId));
        }
    }

    @Transactional
    void changeStatus(String caseNo, CaseStatus target, long operatorId) {
        if (target == null) {
            throw CsSupport.invalid("target", "target is required.");
        }
        CaseRow r = require(caseNo);
        CaseStatus from = CaseStatus.valueOf(r.status);
        Instant now = now();
        switch (target) {
            case RESOLVED -> throw CsSupport.invalid("target", "Use resolve to resolve a case.");
            case REOPENED -> throw CsSupport.invalid("target", "Use reopen to reopen a case.");
            case ASSIGNED -> CaseActionPolicy.requireOps("ASSIGN", from, instant(r.resolvedAt), now);
            case WAIT_REQUESTER, WAIT_INTERNAL, CLOSED ->
                CaseActionPolicy.requireOps(target.name(), from, instant(r.resolvedAt), now);
            default -> CaseTransitions.require(from, target);
        }
        if (target == CaseStatus.ASSIGNED && r.assigneeId == null) {
            r.assigneeId = operatorId;
        }
        if (target == CaseStatus.CLOSED && r.resolutionCode == null) {
            r.resolutionCode = from == CaseStatus.WAIT_REQUESTER ? "NO_RESPONSE" : "DUPLICATE";
        }
        move(r, target, now);
        save(r, now);
        timeline(
                caseNo,
                null,
                "STATUS_CHANGED",
                from.name(),
                target.name(),
                "AGENT",
                operatorId,
                null,
                null,
                "ALL",
                now);
    }

    @Transactional
    void resolve(String caseNo, String resolutionCode, String summary, long operatorId) {
        CaseRow r = require(caseNo);
        Instant now = now();
        CaseActionPolicy.requireOps("RESOLVE", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now);
        String code = resolutionCode == null ? "" : resolutionCode.trim().toUpperCase();
        if (!RESOLUTION_CODES.contains(code)) {
            throw CsSupport.invalid("resolutionCode", "Unknown resolution code.");
        }
        resolveInternal(r, code, CsSupport.optional(summary, "summary", 500), "AGENT", operatorId, now);
    }

    /** 结案（坐席、外部工具关闭、买家撤回共用）；发 CaseResolved。 */
    void resolveInternal(CaseRow r, String code, String summary, String actorType, long actorId, Instant now) {
        String from = r.status;
        move(r, CaseStatus.RESOLVED, now);
        r.resolvedAt = ldt(now);
        r.resolutionCode = code;
        r.resolutionSummary = summary;
        save(r, now);
        timeline(
                r.caseNo,
                null,
                "RESOLVED",
                from,
                r.status,
                actorType,
                actorId,
                code + (summary == null ? "" : ": " + summary),
                null,
                "ALL",
                now);
        publisher.publishEvent(resolvedEvent(r, now));
    }

    private CaseResolved resolvedEvent(CaseRow r, Instant now) {
        Instant created = instant(r.createdAt);
        Instant first = instant(r.firstRespondedAt);
        Instant deadline = instant(r.slaResolveAt);
        return new CaseResolved(
                DomainEvent.newEventId(),
                r.caseNo,
                now,
                r.caseNo,
                r.type,
                r.requesterId,
                r.requesterType,
                r.resolutionCode,
                first == null ? -1 : Duration.between(created, first).toSeconds(),
                Duration.between(created, now).toSeconds(),
                deadline != null && now.isAfter(deadline));
    }

    @Transactional
    void reopen(String caseNo, String reason, long operatorId) {
        CaseRow r = require(caseNo);
        Instant now = now();
        CaseActionPolicy.requireOps("REOPEN", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now);
        reopenInternal(r, "AGENT", operatorId, CsSupport.optional(reason, "reason", 500), now);
    }

    private void reopenInternal(CaseRow r, String actorType, long actorId, String reason, Instant now) {
        String from = r.status;
        move(r, CaseStatus.REOPENED, now);
        r.reopenCount = (r.reopenCount == null ? 0 : r.reopenCount) + 1;
        r.resolvedAt = null;
        r.resolutionCode = null;
        r.resolutionSummary = null;
        save(r, now);
        timeline(r.caseNo, null, "REOPENED", from, r.status, actorType, actorId, reason, null, "ALL", now);
    }

    /** 关联订单 / 售后单：订单须属于工单请求方（买家），带出 sellerId 与父单号。 */
    @Transactional
    void linkOrder(String caseNo, String orderNo, String aftersaleNo, long operatorId) {
        CaseRow r = require(caseNo);
        Instant now = now();
        CaseActionPolicy.requireOps("LINK_ORDER", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now);
        String o = CsSupport.optional(orderNo, "orderNo", 32);
        String a = CsSupport.optional(aftersaleNo, "aftersaleNo", 32);
        if (o == null && a == null) {
            throw CsSupport.invalid("orderNo", "orderNo or aftersaleNo is required.");
        }
        if (o != null) {
            if (!RequesterType.BUYER.name().equals(r.requesterType) || r.requesterId == 0) {
                throw new BizException(CsError.CS_ORDER_NOT_OWNED);
            }
            OrderDetailView d = ownedOrder(r.requesterId, o);
            r.orderNo = o;
            r.parentOrderNo = blankToEmpty(d.parentOrderNo());
            r.sellerId = d.sellerId();
        }
        if (a != null) {
            r.aftersaleNo = a;
        }
        save(r, now);
        timeline(
                caseNo,
                null,
                "LINKED",
                null,
                null,
                "AGENT",
                operatorId,
                (o == null ? "" : "order=" + o) + (a == null ? "" : " aftersale=" + a),
                null,
                "INTERNAL",
                now);
    }

    // ---------------------------------------------------------------- 请求方操作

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
        Instant now = now();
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
            timeline(
                    r.caseNo,
                    requestId,
                    "REQUESTER_REPLY",
                    null,
                    null,
                    actorType,
                    actorId,
                    content,
                    conversationRef,
                    "INTERNAL",
                    now);
            return false;
        }
        long id = timeline(
                r.caseNo,
                requestId,
                "REQUESTER_REPLY",
                null,
                null,
                actorType,
                actorId,
                content,
                conversationRef,
                "ALL",
                now);
        if (id == 0) {
            return false;
        }
        if (s == CaseStatus.WAIT_REQUESTER) {
            move(r, CaseStatus.ASSIGNED, now);
            save(r, now);
            timeline(r.caseNo, null, "STATUS_CHANGED", s.name(), r.status, "SYSTEM", 0, null, null, "INTERNAL", now);
        } else if (s == CaseStatus.RESOLVED) {
            reopenInternal(r, actorType, actorId, "Requester replied after resolution", now);
        }
        return true;
    }

    /** 买家撤回：按合法迁移走到 CLOSED（经 RESOLVED 时结案码 WITHDRAWN，不发 CaseResolved 邮件事件，变更 #129）。 */
    @Transactional
    void withdraw(CaseRow r, String requestId, long buyerId) {
        Instant now = now();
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
            move(r, step, now);
        }
        r.resolutionCode = "WITHDRAWN";
        if (r.resolvedAt == null) {
            r.resolvedAt = ldt(now);
        }
        save(r, now);
        timeline(
                r.caseNo,
                requestId,
                "STATUS_CHANGED",
                from.name(),
                r.status,
                "BUYER",
                buyerId,
                "Withdrawn by requester",
                null,
                "ALL",
                now);
    }

    @Transactional
    void rate(CaseRow r, long buyerId, int score, String comment) {
        Instant now = now();
        CaseActionPolicy.requireBuyer(
                "RATE", CaseStatus.valueOf(r.status), instant(r.resolvedAt), r.satisfaction != null, now);
        if (score < 1 || score > 5) {
            throw CsSupport.invalid("score", "score must be between 1 and 5.");
        }
        r.satisfaction = score;
        r.satisfactionComment = CsSupport.optional(comment, "comment", 500);
        r.satisfactionAt = ldt(now);
        save(r, now);
        timeline(r.caseNo, null, "RATED", null, null, "BUYER", buyerId, String.valueOf(score), null, "INTERNAL", now);
    }

    /** 外部工具关闭会话：按合法迁移走到 RESOLVED（结案码 ANSWERED）；已结案或已关闭时忽略。 */
    @Transactional
    boolean resolveExternally(CaseRow r, String conversationRef) {
        CaseStatus from = CaseStatus.valueOf(r.status);
        List<CaseStatus> path = CaseTransitions.pathTo(from, CaseStatus.RESOLVED);
        if (!CaseTransitions.isOpen(from) || path.isEmpty()) {
            return false;
        }
        Instant now = now();
        for (CaseStatus step : path.subList(0, path.size() - 1)) {
            move(r, step, now);
        }
        resolveInternal(r, "ANSWERED", null, "SYSTEM", 0, now);
        return true;
    }

    /** 外部会话事件：首次坐席回复记首次响应（不发站内回复邮件——回复已由外部工具发出）。 */
    @Transactional
    void agentRepliedExternally(CaseRow r, String conversationRef) {
        Instant now = now();
        timeline(
                r.caseNo,
                null,
                "CONVERSATION_LINKED",
                null,
                null,
                "AGENT",
                0,
                "Agent replied in support tool",
                conversationRef,
                "INTERNAL",
                now);
        if (r.firstRespondedAt == null) {
            r.firstRespondedAt = ldt(now);
            r.slaFirstResponseAt = null;
            save(r, now);
        }
    }

    /** 自动关单（CaseAutoCloseJob）：RESOLVED 满 7 天 → CLOSED；WAIT_REQUESTER 7 天无回复 → CLOSED（NO_RESPONSE）。 */
    @Transactional
    boolean autoClose(CaseRow r) {
        CaseStatus from = CaseStatus.valueOf(r.status);
        if (!CaseTransitions.canMoveTo(from, CaseStatus.CLOSED)) {
            return false;
        }
        Instant now = now();
        if (from == CaseStatus.WAIT_REQUESTER) {
            r.resolutionCode = "NO_RESPONSE";
            r.resolvedAt = ldt(now);
        }
        move(r, CaseStatus.CLOSED, now);
        if (cases.updateGuarded(stamp(r, now)) == 0) {
            return false;
        }
        timeline(
                r.caseNo,
                null,
                "STATUS_CHANGED",
                from.name(),
                CaseStatus.CLOSED.name(),
                "SYSTEM",
                0,
                null,
                null,
                "ALL",
                now);
        if (from == CaseStatus.WAIT_REQUESTER) {
            publisher.publishEvent(resolvedEvent(r, now));
        }
        return true;
    }

    /** 工单内发起赔付的前置校验（与详情页 COMPENSATE 动作同一判定）。 */
    void requireCompensable(CaseRow r) {
        CaseActionPolicy.requireOps("COMPENSATE", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now());
    }

    /** 时间线记录赔付（赔付单号与金额，不含个人信息）。 */
    void compensationNote(String caseNo, String content, long operatorId) {
        if (caseNo == null || caseNo.isBlank()) {
            return;
        }
        timeline(
                caseNo,
                null,
                "COMPENSATION",
                null,
                null,
                operatorId == 0 ? "SYSTEM" : "AGENT",
                operatorId,
                content,
                null,
                "INTERNAL",
                now());
    }

    // ---------------------------------------------------------------- 内部

    /** 状态迁移并维护 SLA 暂停 / 顺延。 */
    private void move(CaseRow r, CaseStatus to, Instant now) {
        CaseStatus from = CaseStatus.valueOf(r.status);
        CaseTransitions.require(from, to);
        if (CaseTransitions.pausesSla(from) && !CaseTransitions.pausesSla(to) && r.slaPausedAt != null) {
            Duration paused = Duration.between(instant(r.slaPausedAt), now);
            if (r.slaResolveAt != null && !paused.isNegative()) {
                r.slaResolveAt = ldt(instant(r.slaResolveAt).plus(paused));
            }
            r.slaPausedAt = null;
        }
        if (!CaseTransitions.pausesSla(from) && CaseTransitions.pausesSla(to)) {
            r.slaPausedAt = ldt(now);
        }
        r.status = to.name();
    }

    private void save(CaseRow r, Instant now) {
        if (cases.updateGuarded(stamp(r, now)) == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        r.version = r.version + 1;
    }

    private static CaseRow stamp(CaseRow r, Instant now) {
        r.updatedAt = ldt(now);
        return r;
    }

    /** @return 时间线 id；requestId 重复时返回 0 */
    long timeline(
            String caseNo,
            String requestId,
            String type,
            String from,
            String to,
            String actorType,
            long actorId,
            String content,
            String conversationRef,
            String visibleTo,
            Instant at) {
        CaseEventRow e = new CaseEventRow();
        e.id = ids.nextId();
        e.caseNo = caseNo;
        e.requestId = requestId;
        e.eventType = type;
        e.fromStatus = from;
        e.toStatus = to;
        e.actorType = actorType;
        e.actorId = actorId;
        e.content = content == null ? null : trim(content, 2000);
        e.conversationRef = conversationRef;
        e.visibleTo = visibleTo;
        e.createdAt = ldt(at);
        return events.insertIgnore(e) == 0 ? 0 : e.id;
    }

    private static String trim(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
