package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.SummaryRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** 后台与 b2b 的会话查询。 */
@Service
class ChatQueryService implements ChatSessionQueryApi {

    private static final int MESSAGE_LIMIT = 200;
    private static final int BY_OPPORTUNITY_LIMIT = 50;

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatViews views;
    private final ChatSecrets secrets;
    private final ChatTime time;

    ChatQueryService(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatViews views,
            ChatSecrets secrets,
            ChatTime time) {
        this.sessions = sessions;
        this.messages = messages;
        this.views = views;
        this.secrets = secrets;
        this.time = time;
    }

    @Override
    public PageResult<ChatAgentSessionView> desk(DeskQueue queue, long agentId, PageQuery page) {
        return switch (queue) {
            case WAITING -> page("status = 'WAITING_HUMAN'", List.of(), "wait_deadline_at, id", page);
            case MINE ->
                page(
                        "status = 'HUMAN_ACTIVE' AND agent_id = ?",
                        List.of(agentId),
                        "unanswered_since IS NULL, unanswered_since, last_activity_at DESC, id",
                        page);
            case FOLLOWUP -> page("needs_followup = 1", List.of(), "followup_at, id", page);
            case AI -> page("status = 'AI_ACTIVE'", List.of(), "last_activity_at DESC, id", page);
            case MESSAGE -> page("status = 'MESSAGE_ONLY'", List.of(), "last_activity_at DESC, id", page);
        };
    }

    @Override
    public PageResult<ChatAgentSessionView> search(SessionFilter f, PageQuery page) {
        List<String> where = new ArrayList<>(List.of("1 = 1"));
        List<Object> params = new ArrayList<>();
        if (f.status() != null) {
            where.add("status = ?");
            params.add(f.status().name());
        }
        if (f.needsFollowup() != null) {
            where.add("needs_followup = ?");
            params.add(f.needsFollowup() ? 1 : 0);
        }
        if (f.agentId() != null) {
            where.add(ChatSessionRepository.SERVED_BY);
            params.add(f.agentId());
            params.add(f.agentId());
            params.add(f.agentId());
        }
        if (f.keyword() != null && !f.keyword().isBlank()) {
            where.add("EXISTS (SELECT 1 FROM chat_message m WHERE m.session_id = chat_session.id"
                    + " AND m.masked_text LIKE ?)");
            String k = f.keyword()
                    .strip()
                    .replace("\\", "\\\\")
                    .replace("%", "\\%")
                    .replace("_", "\\_");
            params.add("%" + k + "%");
        }
        if (f.from() != null) {
            where.add("last_activity_at >= ?");
            params.add(ChatTime.utc(f.from()));
        }
        if (f.to() != null) {
            where.add("last_activity_at < ?");
            params.add(ChatTime.utc(f.to()));
        }
        return page(String.join(" AND ", where), params, "last_activity_at DESC, id DESC", page);
    }

    @Override
    public Optional<ChatAgentSessionView> find(long sessionId) {
        LocalDateTime now = time.now();
        return sessions.find(sessionId).map(r -> views.agent(r, now));
    }

    @Override
    public List<ChatAgentSessionView> byOpportunity(String opportunityNo) {
        LocalDateTime now = time.now();
        return sessions
                .list(
                        "opportunity_no = ?",
                        List.<Object>of(opportunityNo),
                        "last_activity_at DESC, id DESC",
                        BY_OPPORTUNITY_LIMIT,
                        0)
                .stream()
                .map(r -> views.agent(r, now))
                .toList();
    }

    @Override
    public List<ChatMessageView> messages(long sessionId, int after, int limit) {
        return views.staffMessages(messages.after(sessionId, Math.max(0, after), Math.clamp(limit, 1, MESSAGE_LIMIT)));
    }

    @Override
    public boolean served(long sessionId, long agentId) {
        Optional<ChatSessionRow> r = sessions.find(sessionId);
        return r.isPresent()
                && switch (ChatSessionStatus.valueOf(r.get().status)) {
                    case HUMAN_ACTIVE -> r.get().agentId != null && r.get().agentId == agentId;
                    case CLOSED ->
                        messages.lastAgent(sessionId).filter(a -> a == agentId).isPresent();
                    default -> false;
                };
    }

    @Override
    public Map<Long, Integer> messageCounts(Collection<Long> sessionIds) {
        return messages.spokenCounts(sessionIds);
    }

    @Override
    public List<SessionEvent> events(long sessionId) {
        return messages.events(sessionId).stream()
                .map(e -> new SessionEvent(
                        e.type(),
                        status(e.fromStatus()),
                        status(e.toStatus()),
                        e.reason(),
                        ChatSender.valueOf(e.actorType()),
                        e.actorId(),
                        ChatTime.instant(e.createdAt())))
                .toList();
    }

    @Override
    public Optional<Summary> latestSummary(long sessionId) {
        return messages.latestSummary(sessionId).map(this::summary);
    }

    @Override
    public List<Summary> summaries(long sessionId) {
        return messages.summaries(sessionId).stream().map(this::summary).toList();
    }

    private Summary summary(SummaryRow s) {
        return new Summary(
                s.versionNo(), s.uptoSeq(), secrets.decrypt(s.contentCipher()), ChatTime.instant(s.createdAt()));
    }

    private PageResult<ChatAgentSessionView> page(String where, List<Object> params, String order, PageQuery page) {
        LocalDateTime now = time.now();
        List<ChatAgentSessionView> items = sessions.list(where, params, order, page.size(), page.offset()).stream()
                .map(r -> views.agent(r, now))
                .toList();
        return PageResult.of(items, sessions.count(where, params), page);
    }

    private static ChatSessionStatus status(String s) {
        return s == null ? null : ChatSessionStatus.valueOf(s);
    }
}
