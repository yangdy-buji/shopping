package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatFollowupReason;
import com.yuanyuan.chat.api.ChatHandoffReason;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSystemCode;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import com.yuanyuan.chat.domain.ChatIdentity;
import com.yuanyuan.chat.domain.ChatRoutingPolicy;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Decision;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.events.chat.ChatActivity;
import com.yuanyuan.events.chat.ChatHandoffRequested;
import com.yuanyuan.events.chat.ChatSessionClosed;
import java.time.LocalDateTime;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话的唯一写入口：全部在调用方的事务里、持有会话行锁时调用（{@link #lock}）。所有消息（含系统消息）都经 {@link #append} 取
 * {@code last_seq + 1}，所以提交顺序等于 seq 顺序。
 */
@Component
class ChatWriter {

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatPresenceService presence;
    private final ChatAiAvailability ai;
    private final ChatSecrets secrets;
    private final ChatSettings settings;
    private final ChatChanges changes;
    private final ChatTime time;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;

    ChatWriter(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatPresenceService presence,
            ChatAiAvailability ai,
            ChatSecrets secrets,
            ChatSettings settings,
            ChatChanges changes,
            ChatTime time,
            IdGenerator ids,
            ApplicationEventPublisher events) {
        this.sessions = sessions;
        this.messages = messages;
        this.presence = presence;
        this.ai = ai;
        this.secrets = secrets;
        this.settings = settings;
        this.changes = changes;
        this.time = time;
        this.ids = ids;
        this.events = events;
    }

    /** 操作者；id 只有坐席有。 */
    record Actor(ChatSender type, Long id) {

        static final Actor BUYER = new Actor(ChatSender.BUYER, null);
        static final Actor SYSTEM = new Actor(ChatSender.SYSTEM, null);

        static Actor agent(long id) {
            return new Actor(ChatSender.AGENT, id);
        }
    }

    /** 锁会话行；不存在或已匿名化抛 CHAT_NOT_FOUND。 */
    @Transactional(propagation = Propagation.MANDATORY)
    ChatSessionRow lock(long sessionId) {
        return sessions.lock(sessionId)
                .filter(r -> r.anonymizedAt == null)
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    MessageRow append(ChatSessionRow r, ChatSender sender, Long agentId, String clientMessageId, String text) {
        return append(r, sender, null, agentId, clientMessageId, text);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void system(ChatSessionRow r, ChatSystemCode code) {
        append(r, ChatSender.SYSTEM, code, null, null, null);
    }

    private MessageRow append(
            ChatSessionRow r,
            ChatSender sender,
            ChatSystemCode code,
            Long agentId,
            String clientMessageId,
            String text) {
        LocalDateTime now = time.now();
        MessageRow m = new MessageRow(
                ids.nextId(),
                r.id,
                ++r.lastSeq,
                sender.name(),
                code == null ? null : code.name(),
                agentId,
                clientMessageId,
                r.language,
                secrets.encrypt(text),
                PiiMasker.scrub(text),
                null,
                null,
                null,
                now);
        messages.insert(m);
        switch (sender) {
            case BUYER -> {
                r.buyerMsgCount++;
                r.lastBuyerSeq = m.seq();
                r.lastBuyerAt = now;
                r.lastActivityAt = now;
                if (ChatSessionStatus.HUMAN_ACTIVE.name().equals(r.status) && r.unansweredSince == null) {
                    r.unansweredSince = now;
                }
            }
            case AGENT -> {
                r.lastAgentSeq = m.seq();
                r.lastReplySeq = m.seq();
                r.lastAgentAt = now;
                r.lastActivityAt = now;
                r.unansweredSince = null;
            }
            case AI -> {
                r.lastReplySeq = m.seq();
                r.lastActivityAt = now;
            }
            case SYSTEM -> {}
        }
        if (sender != ChatSender.SYSTEM) {
            activity(r, now);
        }
        return m;
    }

    /** 已登录或已有商机的会话：每个 UTC 日的首次往来发一次事件（b2b 据此顺延留存）。 */
    private void activity(ChatSessionRow r, LocalDateTime now) {
        if ((r.contactId == null && r.opportunityNo == null)
                || now.toLocalDate().equals(r.activityOn)) {
            return;
        }
        r.activityOn = now.toLocalDate();
        events.publishEvent(new ChatActivity(
                DomainEvent.newEventId(),
                Long.toString(r.id),
                ChatTime.instant(now),
                r.contactId,
                r.opportunityNo,
                ChatIdentity.CODE));
    }

    /** 按路由策略处理一件事；当前状态不允许抛 CHAT_CONFLICT。 */
    @Transactional(propagation = Propagation.MANDATORY)
    Decision route(ChatSessionRow r, Event event, ChatHandoffReason reason, Actor actor) {
        LocalDateTime now = time.now();
        Decision d = ChatRoutingPolicy.decide(new ChatRoutingPolicy.Input(
                ChatSessionStatus.valueOf(r.status),
                event,
                reason,
                ai.available(),
                presence.anyAvailable(),
                r.autoHoldUntil != null && r.autoHoldUntil.isAfter(now),
                r.reopenUntil != null && r.reopenUntil.isAfter(now),
                r.unanswered(),
                r.needsFollowup,
                r.handoffRound != null && r.handoffRound == r.buyerMsgCount,
                r.contactSubmitted,
                r.cardRound,
                r.buyerMsgCount,
                settings.cardRounds()));
        if (!d.allowed()) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        ChatSessionStatus from = ChatSessionStatus.valueOf(r.status);
        boolean wasClosed = from == ChatSessionStatus.CLOSED;
        if (d.to() != from) {
            move(r, from, d.to(), event, now);
            messages.insertEvent(
                    ids.nextId(),
                    r.id,
                    "STATUS",
                    from.name(),
                    d.to().name(),
                    reason == null ? event.name() : reason.name(),
                    actor.type().name(),
                    actor.id(),
                    now);
        }
        if (wasClosed || event == Event.HANDOFF) {
            r.lastActivityAt = now;
        }
        if (event == Event.HANDOFF) {
            r.handoffRound = r.buyerMsgCount;
        }
        d.system().forEach(code -> system(r, code));
        if (d.showCard()) {
            r.cardRound = r.buyerMsgCount;
        }
        if (d.holdAuto()) {
            r.autoHoldUntil = now.plus(settings.autoHold());
        }
        if (d.leaveMessage()) {
            followup(
                    r,
                    d.to() == ChatSessionStatus.CLOSED
                            ? ChatFollowupReason.UNANSWERED
                            : ChatFollowupReason.MESSAGE_LEFT,
                    true,
                    actor);
        }
        if (d.handoffRequested()) {
            events.publishEvent(new ChatHandoffRequested(
                    DomainEvent.newEventId(),
                    Long.toString(r.id),
                    ChatTime.instant(now),
                    handoffReason(event, reason),
                    d.to() == ChatSessionStatus.WAITING_HUMAN,
                    r.opportunityNo,
                    ChatIdentity.CODE));
        }
        if (d.to() == ChatSessionStatus.CLOSED && !wasClosed) {
            events.publishEvent(new ChatSessionClosed(
                    DomainEvent.newEventId(),
                    Long.toString(r.id),
                    ChatTime.instant(now),
                    r.closeReason,
                    r.lastSeq,
                    r.opportunityNo,
                    ChatIdentity.CODE));
        }
        return d;
    }

    /** 置待跟进；mail 为 true 时登记员工邮件（由任务发，10 分钟去重）。已有原因不被留言覆盖。 */
    @Transactional(propagation = Propagation.MANDATORY)
    void followup(ChatSessionRow r, ChatFollowupReason reason, boolean mail, Actor actor) {
        LocalDateTime now = time.now();
        boolean changed = !r.needsFollowup;
        if (!r.needsFollowup || !ChatFollowupReason.CONTACT_SUBMITTED.name().equals(r.followupReason)) {
            r.followupReason = reason.name();
        }
        r.needsFollowup = true;
        r.followupAt = now;
        if (mail && r.followupMailDue == null) {
            r.followupMailDue = now;
        }
        if (changed) {
            messages.insertEvent(
                    ids.nextId(),
                    r.id,
                    "FOLLOWUP",
                    null,
                    null,
                    reason.name(),
                    actor.type().name(),
                    actor.id(),
                    now);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void event(ChatSessionRow r, String type, String reason, Actor actor) {
        messages.insertEvent(
                ids.nextId(), r.id, type, null, null, reason, actor.type().name(), actor.id(), time.now());
    }

    /** 写回并在提交后唤醒连接。 */
    @Transactional(propagation = Propagation.MANDATORY)
    void save(ChatSessionRow r) {
        if (sessions.update(r, time.now()) == 0) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        changes.changed(r.id);
    }

    private void move(ChatSessionRow r, ChatSessionStatus from, ChatSessionStatus to, Event event, LocalDateTime now) {
        r.status = to.name();
        r.waitDeadlineAt = to == ChatSessionStatus.WAITING_HUMAN ? now.plus(settings.waitForAgent()) : null;
        if (from == ChatSessionStatus.HUMAN_ACTIVE) {
            r.agentId = null;
            r.agentName = null;
            r.unansweredSince = null;
        }
        if (to == ChatSessionStatus.HUMAN_ACTIVE) {
            // 从接起时起算：之前等的时间不算在坐席头上
            r.unansweredSince = r.unanswered() ? now : null;
            r.autoHoldUntil = null;
            r.unresolvedCount = 0;
            r.lastActivityAt = now;
        }
        if (to == ChatSessionStatus.CLOSED) {
            r.closedAt = now;
            r.closeReason = switch (event) {
                case AGENT_END -> "AGENT";
                case IDLE_TIMEOUT -> "IDLE";
                default -> "BUYER";
            };
            r.reopenUntil = now.plus(settings.reopenWindow());
        } else if (from == ChatSessionStatus.CLOSED) {
            r.closedAt = null;
            r.closeReason = null;
            r.reopenUntil = null;
            r.autoHoldUntil = null;
            r.unresolvedCount = 0;
        }
    }

    private static String handoffReason(Event event, ChatHandoffReason reason) {
        return switch (event) {
            case HANDOFF -> reason.name();
            case AGENT_ABSENT -> "AGENT_LEFT";
            case AI_FAILED -> "AI_UNAVAILABLE";
            default -> "NEW_SESSION";
        };
    }
}
