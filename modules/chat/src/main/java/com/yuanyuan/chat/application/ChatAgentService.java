package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatAgentAction;
import com.yuanyuan.chat.api.ChatAgentApi;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatPresenceApi.Presence;
import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatStreamListener;
import com.yuanyuan.chat.api.ChatStreamSubscription;
import com.yuanyuan.chat.application.ChatStreamHub.Frame;
import com.yuanyuan.chat.application.ChatStreamHub.Lane;
import com.yuanyuan.chat.application.ChatStreamHub.Source;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.application.ChatWriter.Extras;
import com.yuanyuan.chat.domain.ChatRoutingPolicy;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.AdminAccountApi;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 坐席处理会话。加锁顺序：会话行 → 坐席在线行。 */
@Service
class ChatAgentService implements ChatAgentApi {

    private static final int NAME_MAX = 80;

    /** 排队等前一条发完最多这么久（一次翻译的时限再多一点）。 */
    private static final Duration TURN_WAIT = Duration.ofSeconds(10);

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatWriter writer;
    private final ChatRoute route;
    private final ChatPresenceService presence;
    private final ChatViews views;
    private final ChatStreamHub hub;
    private final ChatTranslations translations;
    private final ChatTime time;
    private final AdminAccountApi accounts;
    private final TransactionTemplate tx;
    private final ReentrantLock[] turns =
            IntStream.range(0, 256).mapToObj(i -> new ReentrantLock(true)).toArray(ReentrantLock[]::new);

    ChatAgentService(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatWriter writer,
            ChatRoute route,
            ChatPresenceService presence,
            ChatViews views,
            ChatStreamHub hub,
            ChatTranslations translations,
            ChatTime time,
            AdminAccountApi accounts,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.messages = messages;
        this.writer = writer;
        this.route = route;
        this.presence = presence;
        this.views = views;
        this.hub = hub;
        this.translations = translations;
        this.time = time;
        this.accounts = accounts;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public Set<ChatAgentAction> actions(ChatAgentSessionView s, long agentId) {
        boolean mine = s.status() == ChatSessionStatus.HUMAN_ACTIVE && s.agentId() != null && s.agentId() == agentId;
        boolean reopenable = s.reopenUntil() != null && s.reopenUntil().isAfter(ChatTime.instant(time.now()));
        return ChatRoutingPolicy.agentActions(s.status(), mine, reopenable, s.needsFollowup());
    }

    @Override
    public ChatAgentSessionView accept(long sessionId, long agentId) {
        // 等待已到期的先按到期处理（单独提交，接起被拒也不回滚）
        sessions.find(sessionId).ifPresent(route::settled);
        return tx.execute(s -> {
            ChatSessionRow r = writer.lock(sessionId);
            if (mine(r, agentId)) {
                return view(r);
            }
            requireCapacity(agentId, ChatError.CHAT_AGENT_OFFLINE, ChatError.CHAT_AGENT_FULL);
            writer.route(r, Event.AGENT_ACCEPT, null, Actor.agent(agentId));
            assign(r, agentId);
            writer.save(r);
            translations.dueAfterCommit(sessionId);
            return view(r);
        });
    }

    @Override
    @Transactional
    public ChatAgentSessionView takeOver(long sessionId, long agentId) {
        ChatSessionRow r = writer.lock(sessionId);
        if (mine(r, agentId)) {
            return view(r);
        }
        if (presence.presence(agentId).status() == ChatPresenceStatus.OFFLINE) {
            throw new BizException(ChatError.CHAT_AGENT_OFFLINE);
        }
        writer.route(r, Event.AGENT_TAKEOVER, null, Actor.agent(agentId));
        assign(r, agentId);
        writer.save(r);
        translations.dueAfterCommit(sessionId);
        return view(r);
    }

    @Override
    public ChatMessageView send(long sessionId, long agentId, String clientMessageId, String text, String translation) {
        String clientId = ChatTexts.clientMessageId(clientMessageId);
        String body = ChatTexts.text(text);
        String given = translation == null ? null : ChatTexts.translation(translation);
        // 先译后落库要几秒：同一会话排队，后发的短消息不会插到先发的前面（本实例；同一坐席的请求通常落在同一会话页面）
        ReentrantLock turn = turns[Math.floorMod(Long.hashCode(sessionId), turns.length)];
        boolean waited;
        try {
            waited = turn.tryLock(TURN_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        try {
            return sendInTurn(sessionId, agentId, clientId, body, given, waited);
        } finally {
            if (waited) {
                turn.unlock();
            }
        }
    }

    /** @param waited 没等到前面的发完：不再译，照发并标未翻译，请求线程不会越积越多 */
    private ChatMessageView sendInTurn(
            long sessionId, long agentId, String clientId, String body, String given, boolean waited) {
        // 先译后落库：下行只推新序号，晚到的译文买家看不到。调模型不在事务里，所以先核对一遍再译，锁行后再核一次
        ChatSessionRow seen = sessions.find(sessionId)
                .filter(r -> r.anonymizedAt == null)
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
        Optional<MessageRow> replay = sent(seen, agentId, clientId);
        if (replay.isPresent()) {
            return views.staffMessage(replay.get());
        }
        Extras extras = extras(seen, body, given, waited);
        return tx.execute(s -> {
            ChatSessionRow r = writer.lock(sessionId);
            Optional<MessageRow> again = sent(r, agentId, clientId);
            if (again.isPresent()) {
                return views.staffMessage(again.get());
            }
            MessageRow m = writer.append(r, ChatSender.AGENT, agentId, clientId, body, extras);
            writer.save(r);
            return views.staffMessage(m);
        });
    }

    /** 已发过的返回那一条；号被别人用了、或不是自己正在接待的抛 CHAT_CONFLICT。 */
    private Optional<MessageRow> sent(ChatSessionRow r, long agentId, String clientId) {
        Optional<MessageRow> m = messages.findByClientId(r.id, ChatSender.AGENT.name(), clientId);
        if (m.isPresent() && m.get().agentId() == agentId) {
            return m;
        }
        if (m.isPresent() || !mine(r, agentId)) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        return Optional.empty();
    }

    private Extras extras(ChatSessionRow r, String body, String given, boolean translate) {
        if (given != null) {
            return new Extras(null, Map.of(r.language, given), null, List.of(), false);
        }
        if (!translations.neededForBuyer(body, r.language)) {
            return Extras.NONE;
        }
        return (translate ? translations.forBuyer(body, r.language) : Optional.<String>empty())
                .map(t -> new Extras(null, Map.of(r.language, t), null, List.of(), false))
                .orElseGet(() -> new Extras(null, Map.of(), null, List.of(), true));
    }

    @Override
    @Transactional
    public void end(long sessionId, long agentId) {
        ChatSessionRow r = writer.lock(sessionId);
        if (!mine(r, agentId)) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        writer.route(r, Event.AGENT_END, null, Actor.agent(agentId));
        writer.save(r);
    }

    @Override
    @Transactional
    public ChatAgentSessionView transfer(long sessionId, long fromAgentId, long toAgentId) {
        ChatSessionRow r = writer.lock(sessionId);
        if (!mine(r, fromAgentId) || fromAgentId == toAgentId) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        requireCapacity(toAgentId, ChatError.CHAT_TARGET_OFFLINE, ChatError.CHAT_TARGET_FULL);
        assign(r, toAgentId);
        if (r.unansweredSince != null) {
            r.unansweredSince = time.now();
        }
        writer.event(r, "TRANSFER", "OUT", Actor.agent(fromAgentId));
        writer.event(r, "TRANSFER", "IN", Actor.agent(toAgentId));
        writer.save(r);
        return view(r);
    }

    @Override
    @Transactional
    public void clearFollowup(long sessionId, long agentId) {
        ChatSessionRow r = writer.lock(sessionId);
        if (!r.needsFollowup) {
            return;
        }
        r.needsFollowup = false;
        r.followupReason = null;
        r.followupAt = null;
        r.followupMailDue = null;
        writer.event(r, "FOLLOWUP", "CLEARED", Actor.agent(agentId));
        writer.save(r);
    }

    @Override
    public ChatStreamSubscription stream(
            long sessionId, long agentId, int after, ChatStreamListener<ChatAgentSessionView> listener) {
        sessions.find(sessionId)
                .filter(r -> r.anonymizedAt == null)
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
        return hub.open(
                sessionId,
                Lane.STAFF,
                "a:" + agentId,
                null,
                after,
                new Source<>() {
                    @Override
                    public Optional<Frame<ChatAgentSessionView>> read(int seq) {
                        return sessions.find(sessionId)
                                .map(route::settled)
                                .filter(s -> s.anonymizedAt == null)
                                .map(s -> {
                                    List<MessageRow> rows = s.lastSeq > seq
                                            ? messages.after(sessionId, seq, ChatBuyerService.PAGE_LIMIT)
                                            : List.of();
                                    return new Frame<>(
                                            view(s),
                                            views.staffMessages(rows),
                                            rows.size() == ChatBuyerService.PAGE_LIMIT,
                                            s.translationRev);
                                });
                    }

                    @Override
                    public List<ChatMessageView> updated(int rev, int uptoSeq) {
                        return views.staffMessages(
                                messages.translatedAfter(sessionId, rev, uptoSeq, ChatBuyerService.PAGE_LIMIT));
                    }

                    @Override
                    public boolean allowed() {
                        // 员工会话与权限由接口层的 listener.allowed() 复核
                        return true;
                    }

                    @Override
                    public boolean sameState(ChatAgentSessionView before, ChatAgentSessionView now) {
                        return before.sameState(now);
                    }

                    @Override
                    public void seen(int seq) {
                        // 坐席的连接不算买家在线
                    }
                },
                listener);
    }

    private static boolean mine(ChatSessionRow r, long agentId) {
        return ChatSessionStatus.HUMAN_ACTIVE.name().equals(r.status) && r.agentId != null && r.agentId == agentId;
    }

    private void requireCapacity(long agentId, ChatError offline, ChatError full) {
        presence.lock(agentId);
        Presence p = presence.presence(agentId);
        if (p.status() != ChatPresenceStatus.ONLINE) {
            throw new BizException(offline);
        }
        if (!p.available()) {
            throw new BizException(full);
        }
    }

    private void assign(ChatSessionRow r, long agentId) {
        String name = accounts.getAccount(agentId).name();
        r.agentId = agentId;
        r.agentName = name == null ? null : name.length() > NAME_MAX ? name.substring(0, NAME_MAX) : name;
    }

    private ChatAgentSessionView view(ChatSessionRow r) {
        return views.agent(r, time.now());
    }
}
