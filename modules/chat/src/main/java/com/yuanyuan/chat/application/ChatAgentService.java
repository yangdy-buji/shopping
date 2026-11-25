package com.yuanyuan.chat.application;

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
import com.yuanyuan.chat.application.ChatStreamHub.Source;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.AdminAccountApi;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 坐席处理会话。加锁顺序：会话行 → 坐席在线行。 */
@Service
class ChatAgentService implements ChatAgentApi {

    private static final int NAME_MAX = 80;

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatWriter writer;
    private final ChatPresenceService presence;
    private final ChatViews views;
    private final ChatStreamHub hub;
    private final ChatTime time;
    private final AdminAccountApi accounts;

    ChatAgentService(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatWriter writer,
            ChatPresenceService presence,
            ChatViews views,
            ChatStreamHub hub,
            ChatTime time,
            AdminAccountApi accounts) {
        this.sessions = sessions;
        this.messages = messages;
        this.writer = writer;
        this.presence = presence;
        this.views = views;
        this.hub = hub;
        this.time = time;
        this.accounts = accounts;
    }

    @Override
    @Transactional
    public ChatAgentSessionView accept(long sessionId, long agentId) {
        ChatSessionRow r = writer.lock(sessionId);
        if (mine(r, agentId)) {
            return view(r);
        }
        requireCapacity(agentId);
        writer.route(r, Event.AGENT_ACCEPT, null, Actor.agent(agentId));
        assign(r, agentId);
        writer.save(r);
        return view(r);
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
        return view(r);
    }

    @Override
    @Transactional
    public ChatMessageView send(long sessionId, long agentId, String clientMessageId, String text) {
        String clientId = ChatTexts.clientMessageId(clientMessageId);
        String body = ChatTexts.text(text);
        ChatSessionRow r = writer.lock(sessionId);
        Optional<MessageRow> sent = messages.findByClientId(sessionId, ChatSender.AGENT.name(), clientId);
        if (sent.isPresent() && sent.get().agentId() == agentId) {
            return views.staffMessage(sent.get());
        }
        if (sent.isPresent() || !mine(r, agentId)) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        MessageRow m = writer.append(r, ChatSender.AGENT, agentId, clientId, body);
        writer.save(r);
        return views.staffMessage(m);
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
        requireCapacity(toAgentId);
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
                "a:" + agentId,
                after,
                new Source<>() {
                    @Override
                    public Optional<Frame<ChatAgentSessionView>> read(int seq) {
                        return sessions.find(sessionId)
                                .filter(s -> s.anonymizedAt == null)
                                .map(s -> {
                                    List<MessageRow> rows = s.lastSeq > seq
                                            ? messages.after(sessionId, seq, ChatBuyerService.PAGE_LIMIT)
                                            : List.of();
                                    return new Frame<>(
                                            view(s),
                                            views.staffMessages(rows),
                                            rows.size() == ChatBuyerService.PAGE_LIMIT);
                                });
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

    private void requireCapacity(long agentId) {
        presence.lock(agentId);
        Presence p = presence.presence(agentId);
        if (p.status() != ChatPresenceStatus.ONLINE) {
            throw new BizException(ChatError.CHAT_AGENT_OFFLINE);
        }
        if (!p.available()) {
            throw new BizException(ChatError.CHAT_AGENT_FULL);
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
