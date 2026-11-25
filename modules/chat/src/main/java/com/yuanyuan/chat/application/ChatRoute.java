package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.job.JobRound;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 到期处理：等待坐席超时、坐席离线未回、AI 认领卡死、闲置关闭。扫表逐条处理，锁行后再判一次；写消息时也先判一次。 */
@Component
class ChatRoute {

    private static final Logger log = LoggerFactory.getLogger(ChatRoute.class);
    private static final int BATCH = 200;
    /** 买家的话等了这么久还没有 AI 在答，视为触发丢了。 */
    private static final Duration AI_STUCK = Duration.ofSeconds(10);

    private final ChatSessionRepository sessions;
    private final ChatWriter writer;
    private final ChatPresenceService presence;
    private final ChatSettings settings;
    private final ChatAiResponder responder;
    private final ChatTime time;
    private final TransactionTemplate tx;

    ChatRoute(
            ChatSessionRepository sessions,
            ChatWriter writer,
            ChatPresenceService presence,
            ChatSettings settings,
            ChatAiResponder responder,
            ChatTime time,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.writer = writer;
        this.presence = presence;
        this.settings = settings;
        this.responder = responder;
        this.time = time;
        this.tx = new TransactionTemplate(txManager);
    }

    /** 已持有行锁：到期的先处理；返回是否有变化（由调用方写回）。 */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean settleOverdue(ChatSessionRow r) {
        if (waitOver(r)) {
            writer.route(r, Event.WAIT_TIMEOUT, null, Actor.SYSTEM);
            return true;
        }
        if (agentGone(r)) {
            writer.route(r, Event.AGENT_ABSENT, null, Actor.SYSTEM);
            return true;
        }
        return false;
    }

    /** 读时判定：到期的先处理（锁行复核），返回最新的行。读接口、下行连接与接起前调用。 */
    ChatSessionRow settled(ChatSessionRow r) {
        if (!waitOver(r) && !agentGone(r)) {
            return r;
        }
        tx.executeWithoutResult(s -> sessions.lock(r.id)
                .filter(x -> x.anonymizedAt == null)
                .ifPresent(x -> {
                    if (settleOverdue(x)) {
                        writer.save(x);
                    }
                }));
        return sessions.find(r.id).orElse(r);
    }

    /** 一轮扫描。 */
    void runOnce() {
        LocalDateTime now = time.now();
        boolean nobody = !presence.humanOnline();
        each(sessions.waiting(now, nobody, BATCH), this::settleOverdue);
        each(sessions.unansweredHuman(now.minus(settings.agentIdle()), BATCH), this::settleOverdue);
        each(sessions.aiStuck(now.minus(AI_STUCK), now, BATCH), responder::settleStuck);
        each(sessions.idle(now.minus(settings.idleClose()), BATCH), this::closeIdle);
    }

    private boolean closeIdle(ChatSessionRow r) {
        if (r.closed() || r.lastActivityAt.isAfter(time.now().minus(settings.idleClose()))) {
            return false;
        }
        writer.route(r, Event.IDLE_TIMEOUT, null, Actor.SYSTEM);
        return true;
    }

    /** 等待到期，或等待期间坐席全部离线（不假装排队）。 */
    private boolean waitOver(ChatSessionRow r) {
        if (!ChatSessionStatus.WAITING_HUMAN.name().equals(r.status)) {
            return false;
        }
        return r.waitDeadlineAt == null || !r.waitDeadlineAt.isAfter(time.now()) || !presence.humanOnline();
    }

    /** 接待的坐席已离线，且最早一条未回消息超过时限。 */
    private boolean agentGone(ChatSessionRow r) {
        return ChatSessionStatus.HUMAN_ACTIVE.name().equals(r.status)
                && r.unansweredSince != null
                && !r.unansweredSince.isAfter(time.now().minus(settings.agentIdle()))
                && (r.agentId == null || presence.presence(r.agentId).status() == ChatPresenceStatus.OFFLINE);
    }

    private void each(List<Long> ids, Predicate<ChatSessionRow> work) {
        for (Long id : ids) {
            JobRound.item();
            try {
                tx.executeWithoutResult(s -> sessions.lock(id)
                        .filter(r -> r.anonymizedAt == null)
                        .ifPresent(r -> {
                            if (work.test(r)) {
                                writer.save(r);
                            }
                        }));
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn(
                        "chat route failed, session={} cause={}",
                        id,
                        e.getClass().getSimpleName());
            }
        }
    }
}
