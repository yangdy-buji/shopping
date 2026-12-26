package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.blankToEmpty;
import static com.yuanyuan.cs.application.CsSupport.instant;
import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.CaseActionPolicy;
import com.yuanyuan.cs.domain.CaseTransitions;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.domain.ResolutionCode;
import com.yuanyuan.cs.infrastructure.CaseEventMapper;
import com.yuanyuan.cs.infrastructure.CaseEventRow;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.QueueMapper;
import com.yuanyuan.cs.infrastructure.SlaPolicyRow;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CaseResolved;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import com.yuanyuan.trade.api.OrderDetailView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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

    private final CaseMapper cases;
    private final CaseEventMapper events;
    private final CaseSla caseSla;
    private final QueueMapper queues;
    private final BuyerOrderApi orders;
    private final ApplicationEventPublisher publisher;
    private final IdGenerator ids;
    private final Clock clock;
    private final OrderBizCodeQueryApi bizCodes;

    CaseService(
            CaseMapper cases,
            CaseEventMapper events,
            CaseSla caseSla,
            QueueMapper queues,
            BuyerOrderApi orders,
            ApplicationEventPublisher publisher,
            IdGenerator ids,
            Clock clock,
            OrderBizCodeQueryApi bizCodes) {
        this.cases = cases;
        this.events = events;
        this.caseSla = caseSla;
        this.queues = queues;
        this.orders = orders;
        this.publisher = publisher;
        this.ids = ids;
        this.clock = clock;
        this.bizCodes = bizCodes;
    }

    /**
     * 工单的业务身份（平台 SPI 计划 A6，变更 platform-spi #50）：按子单号、没有时按父单号查交易 {@link OrderBizCodeQueryApi}
     * （父单号得各子单身份的公共祖先）；没有关联订单或查不到为空串。只存储与传递，不参与任何判定。
     */
    String bizCodeOf(String orderNo, String parentOrderNo) {
        for (String no : new String[] {orderNo, parentOrderNo}) {
            if (no != null && !no.isBlank()) {
                String code = bizCodes.bizCodesByOrderNos(List.of(no)).get(no);
                if (code != null && !code.isBlank()) {
                    return code;
                }
            }
        }
        return "";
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
            CaseVisibility firstMessageVisibleTo,
            long offerId) {

        /** 不涉及具体商品的工单（offer_id = 0）。 */
        OpenSpec(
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
                CaseVisibility firstMessageVisibleTo) {
            this(
                    requestId,
                    type,
                    subType,
                    channel,
                    sourceType,
                    sourceNo,
                    requesterType,
                    requesterId,
                    orderNo,
                    parentOrderNo,
                    aftersaleNo,
                    sellerId,
                    priority,
                    queueCode,
                    subject,
                    firstMessage,
                    firstMessageVisibleTo,
                    0L);
        }
    }

    /** 建单结果：created = false 表示幂等命中已有工单。 */
    record Opened(CaseRow row, boolean created) {}

    Instant now() {
        return clock.instant();
    }

    // ---------------------------------------------------------------- 建单

    /**
     * 建工单（按 requestId 幂等，已有的返回 created = false）：指定的队列不存在或已停用时落到 GENERAL，优先级缺省 P3，业务身份按订单取；
     * 按队列、优先级与渠道的时限策略算首次响应截止（服务时间内）与解决截止（自然时间），高峰期按配置放宽。时间线记创建与首条留言，
     * 发 CaseCreated。
     */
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
        CaseRow r = newCase(s, queue, now);
        if (cases.insertIgnore(r) == 0) {
            return new Opened(cases.findByRequest(s.requestId()), false);
        }
        r.reopenCount = 0;
        r.version = 0;
        openingTimeline(r, s, now);
        publishCreated(r, now);
        return new Opened(r, true);
    }

    /** 组装新工单行：状态 NEW，按队列、优先级与渠道的时限策略算首次响应与解决截止。 */
    private CaseRow newCase(OpenSpec s, String queue, Instant now) {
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
        r.offerId = s.offerId();
        r.sellerId = s.sellerId();
        r.bizCode = bizCodeOf(r.orderNo, r.parentOrderNo);
        r.priority = (s.priority() == null ? Priority.P3 : s.priority()).name();
        r.queueCode = queue;
        r.status = CaseStatus.NEW.name();
        r.subject = s.subject().length() > 255 ? s.subject().substring(0, 255) : s.subject();
        SlaPolicyRow sla = caseSla.policy(queue, r.priority, r.channel);
        if (sla != null) {
            r.slaFirstResponseAt = ldt(
                    caseSla.deadline(sla, queue, r.channel, now, caseSla.peakAdjusted(sla.firstResponseMinutes, now)));
            // 解决时限按自然时间（设计 §6：只有首次响应目标标注了“服务时间内”）
            r.slaResolveAt = ldt(now.plus(Duration.ofMinutes(caseSla.peakAdjusted(sla.resolveMinutes, now))));
        }
        r.createdAt = ldt(now);
        r.updatedAt = r.createdAt;
        return r;
    }

    /** 时间线记创建与首条留言（买家经非系统渠道建单时记买家为操作人，否则记系统）。 */
    private void openingTimeline(CaseRow r, OpenSpec s, Instant now) {
        String actorType =
                s.requesterType() == RequesterType.BUYER && s.channel() != CaseChannel.SYSTEM ? "BUYER" : "SYSTEM";
        long actorId = "BUYER".equals(actorType) ? s.requesterId() : 0;
        timeline(
                r.caseNo,
                null,
                "CREATED",
                null,
                CaseStatus.NEW.name(),
                actorType,
                actorId,
                null,
                null,
                CaseVisibility.ALL,
                now);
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
                    s.firstMessageVisibleTo() == null ? CaseVisibility.ALL : s.firstMessageVisibleTo(),
                    now);
        }
    }

    /** 发 CaseCreated。 */
    private void publishCreated(CaseRow r, Instant now) {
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
                r.priority,
                r.bizCode));
    }

    /** 校验订单属于买家（交易只读），返回订单详情（sellerId、父单号）；买家删除过的订单照常可用。不属于时 CS_ORDER_NOT_OWNED。 */
    OrderDetailView ownedOrder(long buyerId, String orderNo) {
        try {
            OrderDetailView d = orders.detailIncludingDeleted(buyerId, orderNo);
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

    /** 按号查工单，没有返回 null。 */
    CaseRow find(String caseNo) {
        return caseNo == null ? null : cases.findByNo(caseNo);
    }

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
                .filter(e -> !requesterOnly || CaseVisibility.visibleToRequester(e.visibleTo))
                .map(CsSupport::event)
                .toList();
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
                CaseVisibility.INTERNAL,
                now);
    }

    @Transactional
    void transfer(String caseNo, String targetQueue, String reason, long operatorId) {
        CaseRow r = require(caseNo);
        CaseActionPolicy.requireOps("TRANSFER", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now());
        String q = CsSupport.require(targetQueue, "targetQueue", 32);
        if (queues.countActive(q) == 0) {
            throw CsSupport.invalid(
                    "targetQueue", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownQueue"));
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
                CaseVisibility.INTERNAL,
                now);
    }

    /**
     * 备注或回复：visibleTo = INTERNAL / SELLER 为内部备注；REQUESTER / ALL 为对请求方可见的回复（记首次响应、发 CaseReplied 通知请求方）。
     */
    @Transactional
    void addNote(String caseNo, String content, String visibleTo, long operatorId) {
        CaseRow r = require(caseNo);
        CaseVisibility vis = visibleTo == null || visibleTo.isBlank()
                ? CaseVisibility.INTERNAL
                : CaseVisibility.parse(visibleTo)
                        .orElseThrow(() -> CsSupport.invalid(
                                "visibleTo",
                                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.visibleToInvalid")));
        boolean reply = vis.visibleToRequester();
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
                    DomainEvent.newEventId(),
                    caseNo,
                    now,
                    caseNo,
                    r.requesterType,
                    r.requesterId,
                    r.channel,
                    eventId,
                    r.bizCode));
        }
    }

    @Transactional
    void changeStatus(String caseNo, CaseStatus target, long operatorId) {
        if (target == null) {
            throw CsSupport.invalid(
                    "target", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.targetRequired"));
        }
        CaseRow r = require(caseNo);
        CaseStatus from = CaseStatus.valueOf(r.status);
        Instant now = now();
        switch (target) {
            case RESOLVED ->
                throw CsSupport.invalid(
                        "target", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.useResolve"));
            case REOPENED ->
                throw CsSupport.invalid(
                        "target", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.useReopen"));
            case ASSIGNED -> CaseActionPolicy.requireOps("ASSIGN", from, instant(r.resolvedAt), now);
            case WAIT_REQUESTER, WAIT_INTERNAL, CLOSED ->
                CaseActionPolicy.requireOps(target.name(), from, instant(r.resolvedAt), now);
            default -> CaseTransitions.require(from, target);
        }
        if (target == CaseStatus.ASSIGNED && r.assigneeId == null) {
            r.assigneeId = operatorId;
        }
        if (target == CaseStatus.CLOSED && r.resolutionCode == null) {
            r.resolutionCode =
                    (from == CaseStatus.WAIT_REQUESTER ? ResolutionCode.NO_RESPONSE : ResolutionCode.DUPLICATE).name();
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
                CaseVisibility.ALL,
                now);
    }

    @Transactional
    void resolve(String caseNo, String resolutionCode, String summary, long operatorId) {
        CaseRow r = require(caseNo);
        Instant now = now();
        CaseActionPolicy.requireOps("RESOLVE", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now);
        ResolutionCode code = ResolutionCode.parse(resolutionCode)
                .orElseThrow(() -> CsSupport.invalid(
                        "resolutionCode",
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownResolutionCode")));
        resolveInternal(r, code, CsSupport.optional(summary, "summary", 500), "AGENT", operatorId, now);
    }

    /** 结案（坐席、外部工具关闭、买家撤回共用）；发 CaseResolved。 */
    void resolveInternal(CaseRow r, ResolutionCode code, String summary, String actorType, long actorId, Instant now) {
        String from = r.status;
        move(r, CaseStatus.RESOLVED, now);
        r.resolvedAt = ldt(now);
        r.resolutionCode = code.name();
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
                CaseVisibility.ALL,
                now);
        publisher.publishEvent(resolvedEvent(r, now));
    }

    /**
     * 业务判定后的结案（投诉裁决、通知处置）：等待中 / 已重开的工单经合法中间状态（ASSIGNED）再结案。
     * 还没有处理人时把判定人记为处理人（走查 C8 / FC-3，变更 5-#795：列表与详情不再显示“未分派”）；已分派给别人的不改。
     */
    void resolveVia(CaseRow r, ResolutionCode code, String summary, String actorType, long actorId, Instant now) {
        if (r.assigneeId == null && "AGENT".equals(actorType) && actorId > 0) {
            r.assigneeId = actorId;
        }
        List<CaseStatus> path = CaseTransitions.pathTo(CaseStatus.valueOf(r.status), CaseStatus.RESOLVED);
        for (CaseStatus step : path.isEmpty() ? List.<CaseStatus>of() : path.subList(0, path.size() - 1)) {
            move(r, step, now);
        }
        resolveInternal(r, code, summary, actorType, actorId, now);
    }

    CaseResolved resolvedEvent(CaseRow r, Instant now) {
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
                deadline != null && now.isAfter(deadline),
                r.bizCode);
    }

    @Transactional
    void reopen(String caseNo, String reason, long operatorId) {
        CaseRow r = require(caseNo);
        Instant now = now();
        CaseActionPolicy.requireOps("REOPEN", CaseStatus.valueOf(r.status), instant(r.resolvedAt), now);
        reopenInternal(r, "AGENT", operatorId, CsSupport.optional(reason, "reason", 500), now);
    }

    void reopenInternal(CaseRow r, String actorType, long actorId, String reason, Instant now) {
        String from = r.status;
        move(r, CaseStatus.REOPENED, now);
        r.reopenCount = (r.reopenCount == null ? 0 : r.reopenCount) + 1;
        r.resolvedAt = null;
        r.resolutionCode = null;
        r.resolutionSummary = null;
        save(r, now);
        timeline(r.caseNo, null, "REOPENED", from, r.status, actorType, actorId, reason, null, CaseVisibility.ALL, now);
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
            throw CsSupport.invalid(
                    "orderNo",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.orderNoOrAftersaleNoRequired"));
        }
        if (o != null) {
            if (!RequesterType.BUYER.name().equals(r.requesterType) || r.requesterId == 0) {
                throw new BizException(CsError.CS_ORDER_NOT_OWNED);
            }
            OrderDetailView d = ownedOrder(r.requesterId, o);
            r.orderNo = o;
            r.parentOrderNo = blankToEmpty(d.parentOrderNo());
            r.sellerId = d.sellerId();
            // 订单详情已带子单身份（A3）；为空时再查一次交易
            r.bizCode = d.bizCode() == null || d.bizCode().isBlank() ? bizCodeOf(o, r.parentOrderNo) : d.bizCode();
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
                CaseVisibility.INTERNAL,
                now);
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
                CaseVisibility.INTERNAL,
                now());
    }

    // ---------------------------------------------------------------- 内部

    /** 状态迁移并维护 SLA 暂停 / 顺延。 */
    void move(CaseRow r, CaseStatus to, Instant now) {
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

    void save(CaseRow r, Instant now) {
        if (cases.updateGuarded(stamp(r, now)) == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        r.version = r.version + 1;
    }

    /** 法律保留（侵权通知自动保留，设计 §6）：置 / 解除 cs_case.legal_hold 并记时间线。 */
    void legalHold(CaseRow r, boolean hold, String reason, String actorType, long actorId, Instant now) {
        if (cases.setLegalHold(r.caseNo, hold ? 1 : 0, hold ? reason : null, ldt(now)) == 0) {
            return;
        }
        r.legalHold = hold ? 1 : 0;
        r.legalHoldReason = hold ? reason : null;
        timeline(
                r.caseNo,
                null,
                "NOTE",
                null,
                null,
                actorType,
                actorId,
                (hold ? "Legal hold: " : "Legal hold released: ") + (reason == null ? "" : reason),
                null,
                CaseVisibility.INTERNAL,
                now);
    }

    static CaseRow stamp(CaseRow r, Instant now) {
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
            CaseVisibility visibleTo,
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
        e.visibleTo = visibleTo.name();
        e.createdAt = ldt(at);
        return events.insertIgnore(e) == 0 ? 0 : e.id;
    }

    private static String trim(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
