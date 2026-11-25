package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatFollowupReason;
import com.yuanyuan.chat.api.ChatHandoffReason;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSessionView;
import com.yuanyuan.chat.api.ChatStreamListener;
import com.yuanyuan.chat.api.ChatStreamSubscription;
import com.yuanyuan.chat.application.ChatStreamHub.Frame;
import com.yuanyuan.chat.application.ChatStreamHub.Source;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.domain.ChatIdentity;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.chat.infrastructure.ChatVisitorRepository;
import com.yuanyuan.chat.infrastructure.ChatVisitorRepository.VisitorRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 买家侧聊天。归属：访客凭证对上会话的访客，或已登录联系人就是会话绑定的联系人；访客凭证已绑定别的联系人时，
 * 换人登录后不再认这个凭证（同一台电脑不会看到上一个人的会话）。
 */
@Service
class ChatBuyerService implements ChatBuyerApi {

    static final Duration VISITOR_TTL = Duration.ofDays(90);
    static final int PAGE_LIMIT = 100;

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatVisitorRepository visitors;
    private final ChatWriter writer;
    private final ChatRoute route;
    private final ChatViews views;
    private final ChatSecrets secrets;
    private final ChatSettings settings;
    private final ChatStreamHub hub;
    private final ChatTime time;
    private final IdGenerator ids;

    ChatBuyerService(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatVisitorRepository visitors,
            ChatWriter writer,
            ChatRoute route,
            ChatViews views,
            ChatSecrets secrets,
            ChatSettings settings,
            ChatStreamHub hub,
            ChatTime time,
            IdGenerator ids) {
        this.sessions = sessions;
        this.messages = messages;
        this.visitors = visitors;
        this.writer = writer;
        this.route = route;
        this.views = views;
        this.secrets = secrets;
        this.settings = settings;
        this.hub = hub;
        this.time = time;
        this.ids = ids;
    }

    // ---------------------------------------------------------------- 会话

    @Override
    @Transactional
    public Optional<ChatSessionView> openSession(ChatCaller caller) {
        VisitorRow v = bind(visitor(caller, false), caller);
        return sessions.latest(v == null ? null : v.id(), caller.contactId(), true, time.now())
                .map(views::buyer);
    }

    @Override
    @Transactional
    public Optional<ChatSessionView> current(ChatCaller caller) {
        VisitorRow v = bind(visitor(caller, false), caller);
        Long visitorId = v == null ? null : v.id();
        LocalDateTime now = time.now();
        return sessions.latest(visitorId, caller.contactId(), true, now)
                .or(() -> sessions.latest(visitorId, caller.contactId(), false, now))
                .map(views::buyer);
    }

    @Override
    @Transactional
    public Opened open(ChatCaller caller, OpenCommand cmd) {
        String language = ChatTexts.language(cmd.language());
        List<String> slugs = ChatTexts.slugs(cmd.listSlugs());
        LocalDateTime now = time.now();
        // 锁访客行：同一浏览器两个标签页同时打开只建一条
        VisitorRow v = bind(visitor(caller, true), caller);
        Optional<ChatSessionRow> existing = sessions.latest(v == null ? null : v.id(), caller.contactId(), true, now);
        if (v != null) {
            visitors.extend(v.id(), now.plus(VISITOR_TTL), now);
        }
        if (existing.isPresent()) {
            return new Opened(views.buyer(existing.get()), false, null);
        }
        String token = null;
        long visitorId;
        if (v == null) {
            token = secrets.newVisitorToken();
            visitorId = ids.nextId();
            visitors.insert(visitorId, secrets.visitorHash(token), caller.contactId(), now.plus(VISITOR_TTL), now);
        } else {
            visitorId = v.id();
        }
        ChatSessionRow r = new ChatSessionRow();
        r.id = ids.nextId();
        r.bizCode = ChatIdentity.CODE;
        r.visitorId = visitorId;
        r.contactId = caller.contactId();
        r.status = ChatSessionStatus.NEW.name();
        r.language = language;
        r.page = ChatTexts.page(cmd.page());
        r.listingSlug = ChatTexts.slug(cmd.listingSlug());
        r.listSlugs = slugs.isEmpty() ? null : ChatViews.JSON.writeValueAsString(slugs);
        r.lastActivityAt = now;
        r.buyerSeenAt = now;
        r.createdAt = now;
        sessions.insert(r);
        return new Opened(views.buyer(r), true, token);
    }

    @Override
    @Transactional(readOnly = true)
    public ChatSessionView session(ChatCaller caller, long sessionId) {
        return views.buyer(owned(caller, sessionId));
    }

    // ---------------------------------------------------------------- 消息

    @Override
    @Transactional
    public ChatMessageView send(ChatCaller caller, long sessionId, SendCommand cmd) {
        String clientId = ChatTexts.clientMessageId(cmd.clientMessageId());
        String text = ChatTexts.text(cmd.text());
        owned(caller, sessionId);
        ChatSessionRow r = writer.lock(sessionId);
        Optional<MessageRow> sent = messages.findByClientId(sessionId, ChatSender.BUYER.name(), clientId);
        if (sent.isPresent()) {
            return views.buyerMessage(sent.get(), r.language);
        }
        if (cmd.page() != null) {
            r.page = ChatTexts.page(cmd.page());
            r.listingSlug = ChatTexts.slug(cmd.listingSlug());
        }
        // 读时判定：等待或坐席离线已经到期而任务还没跑到，先按到期处理再路由这条消息
        route.settleOverdue(r);
        MessageRow m = writer.append(r, ChatSender.BUYER, null, clientId, text);
        writer.route(r, Event.BUYER_MESSAGE, null, Actor.BUYER);
        writer.save(r);
        sessions.touchSeen(sessionId, 0, time.now());
        return views.buyerMessage(m, r.language);
    }

    @Override
    @Transactional
    public MessagePage messages(ChatCaller caller, long sessionId, int after, int limit) {
        ChatSessionRow r = owned(caller, sessionId);
        int from = Math.max(0, after);
        List<MessageRow> rows = messages.after(sessionId, from, Math.clamp(limit, 1, PAGE_LIMIT));
        // 客户端带上的序号是它确实收到的；这次返回的要等下一次请求才算
        sessions.touchSeen(sessionId, from, time.now());
        return new MessagePage(views.buyerMessages(rows, r.language), views.buyer(r));
    }

    @Override
    public ChatStreamSubscription stream(
            ChatCaller caller, long sessionId, int after, ChatStreamListener<ChatSessionView> listener) {
        ChatSessionRow r = owned(caller, sessionId);
        // 名额按归属算，不看 Cookie 原值：换 Cookie 绕不过上限
        String viewer = caller.contactId() != null ? "c:" + caller.contactId() : "v:" + r.visitorId;
        return hub.open(
                sessionId,
                viewer,
                after,
                new Source<>() {
                    @Override
                    public Optional<Frame<ChatSessionView>> read(int seq) {
                        if (!settings.enabled()) {
                            return Optional.empty();
                        }
                        return sessions.find(sessionId)
                                .filter(s -> s.anonymizedAt == null)
                                .map(s -> frame(s, seq));
                    }

                    @Override
                    public boolean sameState(ChatSessionView before, ChatSessionView now) {
                        return before.sameState(now);
                    }

                    @Override
                    public void seen(int seq) {
                        sessions.touchSeen(sessionId, seq, time.now());
                    }
                },
                listener);
    }

    private Frame<ChatSessionView> frame(ChatSessionRow s, int seq) {
        // 没有新消息时只读一行会话
        List<MessageRow> rows = s.lastSeq > seq ? messages.after(s.id, seq, PAGE_LIMIT) : List.of();
        return new Frame<>(views.buyer(s), views.buyerMessages(rows, s.language), rows.size() == PAGE_LIMIT);
    }

    // ---------------------------------------------------------------- 转人工、关闭、联系方式

    @Override
    @Transactional
    public ChatSessionView handoff(ChatCaller caller, long sessionId) {
        owned(caller, sessionId);
        ChatSessionRow r = writer.lock(sessionId);
        boolean settled = route.settleOverdue(r);
        ChatSessionStatus before = ChatSessionStatus.valueOf(r.status);
        if (before == ChatSessionStatus.WAITING_HUMAN || before == ChatSessionStatus.HUMAN_ACTIVE) {
            if (settled) {
                writer.save(r);
            }
            return views.buyer(r);
        }
        writer.route(r, Event.HANDOFF, ChatHandoffReason.BUYER_REQUEST, Actor.BUYER);
        writer.save(r);
        return views.buyer(r);
    }

    @Override
    @Transactional
    public void close(ChatCaller caller, long sessionId) {
        owned(caller, sessionId);
        ChatSessionRow r = writer.lock(sessionId);
        if (r.closed()) {
            return;
        }
        writer.route(r, Event.BUYER_CLOSE, null, Actor.BUYER);
        writer.save(r);
    }

    @Override
    @Transactional
    public void attachOpportunity(long sessionId, String opportunityNo) {
        ChatSessionRow r = writer.lock(sessionId);
        if (r.contactSubmitted && opportunityNo.equals(r.opportunityNo)) {
            return;
        }
        r.contactSubmitted = true;
        r.opportunityNo = opportunityNo;
        r.lastActivityAt = time.now();
        writer.event(r, "CONTACT", "SUBMITTED", Actor.BUYER);
        // 新商机另有邮件（b2b），这里只进待办
        writer.followup(r, ChatFollowupReason.CONTACT_SUBMITTED, false, Actor.BUYER);
        writer.save(r);
    }

    // ---------------------------------------------------------------- 归属

    private VisitorRow visitor(ChatCaller caller, boolean lock) {
        String hash = secrets.visitorHash(caller.visitorToken());
        if (hash == null) {
            return null;
        }
        return visitors.find(hash, time.now(), lock)
                .filter(v -> caller.contactId() == null
                        || v.contactId() == null
                        || v.contactId().equals(caller.contactId()))
                .orElse(null);
    }

    /** 登录后绑定：访客没有联系人就绑定，并把它没有归属的会话一起绑定。 */
    private VisitorRow bind(VisitorRow v, ChatCaller caller) {
        if (v == null || caller.contactId() == null) {
            return v;
        }
        LocalDateTime now = time.now();
        if (v.contactId() == null && !visitors.bind(v.id(), caller.contactId(), now)) {
            // 同时被另一个联系人绑定了：不认这个凭证
            return null;
        }
        sessions.bindVisitorSessions(v.id(), caller.contactId(), now);
        return new VisitorRow(v.id(), caller.contactId(), v.expiresAt());
    }

    private ChatSessionRow owned(ChatCaller caller, long sessionId) {
        ChatSessionRow r = sessions.find(sessionId)
                .filter(s -> s.anonymizedAt == null)
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
        if (caller.contactId() != null && caller.contactId().equals(r.contactId)) {
            return r;
        }
        VisitorRow v = r.visitorId == null ? null : visitor(caller, false);
        boolean mine = v != null && v.id() == r.visitorId && (r.contactId == null || caller.contactId() == null);
        if (!mine) {
            throw new BizException(ChatError.CHAT_NOT_FOUND);
        }
        return r;
    }
}
