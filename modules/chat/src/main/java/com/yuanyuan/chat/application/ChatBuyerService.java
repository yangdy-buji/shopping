package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.chat.api.ChatContactDirectory;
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
import com.yuanyuan.chat.application.ChatStreamHub.Lane;
import com.yuanyuan.chat.application.ChatStreamHub.Source;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.domain.ChatIdentity;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.SummaryRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.chat.infrastructure.ChatVisitorRepository;
import com.yuanyuan.chat.infrastructure.ChatVisitorRepository.VisitorRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 买家侧聊天。归属见 {@link ChatCaller}：会话绑定了联系人就只认同一联系人的登录，访客凭证只对没绑定的会话有效；
 * 登录时（{@link #identify}）绑定并换发凭证，登出后旧凭证、新凭证匿名都读不到。
 */
@Service
class ChatBuyerService implements ChatBuyerApi {

    static final Duration VISITOR_TTL = Duration.ofDays(90);
    static final int PAGE_LIMIT = 100;

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatVisitorRepository visitors;
    private final ObjectProvider<ChatContactDirectory> contacts;
    private final ChatWriter writer;
    private final ChatRoute route;
    private final ChatViews views;
    private final ChatSecrets secrets;
    private final ChatSettings settings;
    private final ChatStreamHub hub;
    private final ChatTranslations translations;
    private final ChatAiIpQuota ipQuota;
    private final ChatTime time;
    private final IdGenerator ids;
    private final TransactionTemplate tx;

    ChatBuyerService(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatVisitorRepository visitors,
            ObjectProvider<ChatContactDirectory> contacts,
            ChatWriter writer,
            ChatRoute route,
            ChatViews views,
            ChatSecrets secrets,
            ChatSettings settings,
            ChatStreamHub hub,
            ChatTranslations translations,
            ChatAiIpQuota ipQuota,
            ChatTime time,
            IdGenerator ids,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.messages = messages;
        this.visitors = visitors;
        this.contacts = contacts;
        this.writer = writer;
        this.route = route;
        this.views = views;
        this.secrets = secrets;
        this.settings = settings;
        this.hub = hub;
        this.translations = translations;
        this.ipQuota = ipQuota;
        this.time = time;
        this.ids = ids;
        this.tx = new TransactionTemplate(txManager);
    }

    // ---------------------------------------------------------------- 会话

    @Override
    public Identity identify(ChatCaller caller) {
        if (caller.contactId() == null) {
            return new Identity(caller, null);
        }
        VisitorRow seen = visitor(caller, false);
        if (seen == null || seen.contactId() != null) {
            return new Identity(caller, null);
        }
        sessions.ensureContactLock(caller.contactId(), time.now());
        return tx.execute(s -> bind(caller));
    }

    private Identity bind(ChatCaller caller) {
        LocalDateTime now = time.now();
        // 与匿名化串行；匿名化已完成的联系人不再绑定
        sessions.lockContact(caller.contactId());
        if (!contactValid(caller.contactId())) {
            return new Identity(caller, null);
        }
        // 锁住再看一次：并发请求里只有一个换发；晚到的带旧凭证，按联系人照样能读
        VisitorRow v = visitor(caller, true);
        if (v == null || v.contactId() != null) {
            return new Identity(caller, null);
        }
        String token = secrets.newVisitorToken();
        visitors.bind(v.id(), caller.contactId(), secrets.visitorHash(token), now.plus(VISITOR_TTL), now);
        // 逐个按主键锁，不按访客范围更新：与写消息的锁序一致，不会互相等
        for (Long id : sessions.unboundOfVisitor(v.id())) {
            sessions.lock(id)
                    .filter(r -> bindable(r, v.id(), caller.contactId()))
                    .ifPresent(r -> {
                        r.contactId = caller.contactId();
                        writer.save(r);
                    });
        }
        return new Identity(new ChatCaller(token, caller.contactId()), token);
    }

    @Override
    public void forget(String visitorToken) {
        String hash = secrets.visitorHash(visitorToken);
        if (hash != null) {
            visitors.deleteByHash(hash);
        }
    }

    /** 已由别的联系人在这条会话里提交过询盘的不绑：多半是共用的浏览器。 */
    private static boolean bindable(ChatSessionRow r, long visitorId, long contactId) {
        return r.anonymizedAt == null
                && r.contactId == null
                && r.visitorId != null
                && r.visitorId == visitorId
                && (r.linkedContactId == null || r.linkedContactId == contactId);
    }

    @Override
    public Optional<Long> recentConversation(ChatCaller caller) {
        VisitorRow v = caller.contactId() == null ? visitor(caller, false) : null;
        return sessions.latestSpoken(v == null ? null : v.id(), caller.contactId(), time.now())
                .map(r -> r.id);
    }

    @Override
    public Optional<ChatSessionView> openSession(ChatCaller caller) {
        return latest(caller, true).map(views::buyer);
    }

    @Override
    public Optional<ChatSessionView> current(ChatCaller caller) {
        return latest(caller, true).or(() -> latest(caller, false)).map(views::buyer);
    }

    private Optional<ChatSessionRow> latest(ChatCaller caller, boolean open) {
        VisitorRow v = caller.contactId() == null ? visitor(caller, false) : null;
        return sessions.latest(v == null ? null : v.id(), caller.contactId(), open, time.now())
                .map(route::settled);
    }

    @Override
    public Opened open(ChatCaller caller, OpenCommand cmd) {
        String language = ChatTexts.language(cmd.language());
        List<String> slugs = ChatTexts.slugs(cmd.listSlugs());
        if (caller.contactId() != null) {
            sessions.ensureContactLock(caller.contactId(), time.now());
        }
        return tx.execute(s -> create(caller, cmd, language, slugs));
    }

    private Opened create(ChatCaller caller, OpenCommand cmd, String language, List<String> slugs) {
        LocalDateTime now = time.now();
        // 串行：已登录按联系人（可能没有访客凭证），再锁访客行；同一浏览器或同一联系人同时打开只建一条
        if (caller.contactId() != null) {
            sessions.lockContact(caller.contactId());
            // 锁到之后再核：匿名化先作废联系人、再拿这把锁清会话，所以要么它看得到这条会话，要么这里看得到联系人已失效
            if (!contactValid(caller.contactId())) {
                throw new BizException(ChatError.CHAT_NOT_FOUND);
            }
        }
        VisitorRow v = visitor(caller, true);
        Optional<ChatSessionRow> existing = sessions.latest(v == null ? null : v.id(), caller.contactId(), true, now);
        if (existing.isPresent()) {
            return new Opened(views.buyer(existing.get()), false, null);
        }
        if (v != null) {
            visitors.extend(v.id(), now.plus(VISITOR_TTL), now);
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
        r.createdAt = now;
        sessions.insert(r);
        return new Opened(views.buyer(r), true, token);
    }

    @Override
    public ChatSessionView session(ChatCaller caller, long sessionId) {
        return views.buyer(route.settled(owned(caller, sessionId)));
    }

    // ---------------------------------------------------------------- 消息

    @Override
    public ChatMessageView send(ChatCaller caller, long sessionId, SendCommand cmd) {
        String clientId = ChatTexts.clientMessageId(cmd.clientMessageId());
        String text = ChatTexts.text(cmd.text());
        if (cmd.clientIp() != null && settings.aiOn() && settings.aiIpDaily() > 0) {
            // 先核归属；在事务之前记：提交后起的那一轮就要用，而 Redis 不放进事务
            owned(caller, sessionId);
            ipQuota.seen(sessionId, cmd.clientIp());
        }
        return tx.execute(s -> send(caller, sessionId, cmd, clientId, text));
    }

    private ChatMessageView send(ChatCaller caller, long sessionId, SendCommand cmd, String clientId, String text) {
        ChatSessionRow r = lockOwned(caller, sessionId);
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
        if (ChatSessionStatus.HUMAN_ACTIVE.name().equals(r.status)) {
            translations.dueAfterCommit(sessionId);
        }
        return views.buyerMessage(m, r.language);
    }

    @Override
    public MessagePage messages(ChatCaller caller, long sessionId, int after, int limit) {
        ChatSessionRow r = route.settled(owned(caller, sessionId));
        int from = Math.max(0, after);
        List<MessageRow> rows = messages.after(sessionId, from, Math.clamp(limit, 1, PAGE_LIMIT));
        // 客户端带上的序号是它确实收到的；这次返回的要等下一次请求才算
        sessions.touchSeen(sessionId, from, time.now());
        return new MessagePage(views.buyerMessages(rows, r.language), views.buyer(r));
    }

    @Override
    public ChatStreamSubscription stream(
            ChatCaller caller,
            long sessionId,
            int after,
            String clientIp,
            ChatStreamListener<ChatSessionView> listener) {
        ChatSessionRow r = owned(caller, sessionId);
        // 名额按归属算，不看 Cookie 原值：换 Cookie 绕不过上限
        String viewer = caller.contactId() != null ? "c:" + caller.contactId() : "v:" + r.visitorId;
        return hub.open(
                sessionId,
                Lane.BUYER,
                viewer,
                clientIp,
                after,
                new Source<>() {
                    @Override
                    public Optional<Frame<ChatSessionView>> read(int seq) {
                        if (!settings.enabled()) {
                            return Optional.empty();
                        }
                        return sessions.find(sessionId)
                                .map(route::settled)
                                .filter(s -> s.anonymizedAt == null)
                                .map(s -> frame(s, seq));
                    }

                    @Override
                    public boolean allowed() {
                        return settings.enabled()
                                && sessions.find(sessionId)
                                        .filter(s -> isOwner(caller, s))
                                        .isPresent();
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
        ChatSessionRow r = lockOwned(caller, sessionId);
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
        ChatSessionRow r = lockOwned(caller, sessionId);
        if (r.closed()) {
            return;
        }
        writer.route(r, Event.BUYER_CLOSE, null, Actor.BUYER);
        writer.save(r);
    }

    @Override
    @Transactional
    public void attachOpportunity(long sessionId, String opportunityNo) {
        attach(writer.lock(sessionId), opportunityNo);
    }

    @Override
    @Transactional
    public void attachOpportunityIfAbsent(long sessionId, String opportunityNo) {
        sessions.lock(sessionId)
                .filter(r -> r.anonymizedAt == null && r.opportunityNo == null)
                .ifPresent(r -> attach(r, opportunityNo));
    }

    /** 询盘已提交（事件）：记下提交的联系人，会话还没有商机就补挂。会话已不在或已匿名化就不管。 */
    @Transactional
    void inquirySubmitted(long sessionId, long contactId, String opportunityNo) {
        sessions.lock(sessionId).filter(r -> r.anonymizedAt == null).ifPresent(r -> {
            boolean changed = r.linkedContactId == null || (r.linkedContactId != contactId && r.linkedContactId != 0);
            if (changed) {
                r.linkedContactId = r.linkedContactId == null ? contactId : 0L;
            }
            if (r.opportunityNo == null) {
                attach(r, opportunityNo);
            } else if (changed) {
                writer.save(r);
            }
        });
    }

    private void attach(ChatSessionRow r, String opportunityNo) {
        if (r.contactSubmitted && opportunityNo.equals(r.opportunityNo)) {
            return;
        }
        r.contactSubmitted = true;
        r.opportunityNo = opportunityNo;
        r.lastActivityAt = time.now();
        writer.event(r, "CONTACT", "SUBMITTED", Actor.BUYER);
        // 新商机另有邮件（b2b），这里只进待办
        writer.followup(r, ChatFollowupReason.CONTACT_SUBMITTED, false, Actor.BUYER);
        Optional<SummaryRow> summary = messages.latestSummary(r.id);
        if (summary.isPresent() && r.contentSeq() <= r.summarySeq) {
            // 没有新消息不重做：已有的这一版告诉商机
            writer.summaryReady(r, summary.get().versionNo(), summary.get().uptoSeq());
        } else {
            writer.requestSummary(r);
        }
        writer.save(r);
    }

    @Override
    public List<String> interest(ChatCaller caller, long sessionId) {
        ChatSessionRow r = owned(caller, sessionId);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (r.listingSlug != null) {
            out.add(r.listingSlug);
        }
        out.addAll(ChatViews.slugs(r.listSlugs));
        return out.stream().limit(ChatTexts.LIST_MAX).toList();
    }

    // ---------------------------------------------------------------- 归属

    /** 没有联系人目录的实现（只有聊天的装配）时不判。 */
    private boolean contactValid(long contactId) {
        ChatContactDirectory d = contacts.getIfAvailable();
        return d == null || d.valid(contactId);
    }

    /** 已绑定联系人的凭证只有同一联系人登录时才认；匿名按没有凭证处理。 */
    private VisitorRow visitor(ChatCaller caller, boolean lock) {
        String hash = secrets.visitorHash(caller.visitorToken());
        if (hash == null) {
            return null;
        }
        return visitors.find(hash, time.now(), lock)
                .filter(v -> v.contactId() == null || v.contactId().equals(caller.contactId()))
                .orElse(null);
    }

    private ChatSessionRow owned(ChatCaller caller, long sessionId) {
        return sessions.find(sessionId)
                .filter(r -> isOwner(caller, r))
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
    }

    /** 锁行后再核一次归属：核对与加锁之间可能刚好被别的请求绑定。 */
    private ChatSessionRow lockOwned(ChatCaller caller, long sessionId) {
        owned(caller, sessionId);
        ChatSessionRow r = writer.lock(sessionId);
        if (!isOwner(caller, r)) {
            throw new BizException(ChatError.CHAT_NOT_FOUND);
        }
        return r;
    }

    private boolean isOwner(ChatCaller caller, ChatSessionRow r) {
        if (r.anonymizedAt != null) {
            return false;
        }
        if (caller.contactId() != null || r.contactId != null) {
            return caller.contactId() != null && caller.contactId().equals(r.contactId);
        }
        if (r.visitorId == null) {
            return false;
        }
        VisitorRow v = visitor(caller, false);
        return v != null && v.id() == r.visitorId;
    }
}
