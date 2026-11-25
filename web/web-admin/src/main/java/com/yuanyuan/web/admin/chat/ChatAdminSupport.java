package com.yuanyuan.web.admin.chat;

import com.yuanyuan.chat.api.ChatAgentApi;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.chat.api.ChatTranslationApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffSessionQuery;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskMessage;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskMessages;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSession;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSummaries;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSummary;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskTranscript;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 坐席台接口的公共部分：权限、开关、写操作（幂等 + 审计）、看原文的审计、员工名字。
 *
 * <p>不把领域调用包进外层事务：接起要先在自己的事务里做读时判定（被拒也不回滚），外层事务里先有一致性读还会让接待上限按旧快照判。
 * 处理留痕由 {@code chat_event} 与业务同事务写；后台审计在领域调用成功之后单独写，写不上只告警：业务已经生效，
 * 返回失败会释放幂等键，客户端重试就变成 409。看原文相反，审计写不上就不给看。
 */
@Component
class ChatAdminSupport {

    static final String FLAG = "chat.enabled";
    static final String VIEW_ACTION = "chat:transcript:view";
    private static final String TARGET = "chat_session";

    /** 同一员工看同一会话，这个窗口内只记一条（轮询与重连不刷屏）。 */
    static final Duration VIEW_WINDOW = Duration.ofMinutes(10);

    private static final int VIEWED_MAX = 10_000;
    private static final Logger log = LoggerFactory.getLogger(ChatAdminSupport.class);

    private final Set<String> viewed = ConcurrentHashMap.newKeySet();
    private final AtomicLong viewedWindow = new AtomicLong();

    private final ChatAgentApi agents;
    private final ChatSessionQueryApi sessions;
    private final ChatTranslationApi translations;
    private final ChatTranslateLimiter translateLimiter;
    private final JsonMapper json;
    private final AdminAccountApi accounts;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;
    private final FeatureFlags flags;
    private final StaffSessionQuery staffSessions;
    private final Clock clock;

    ChatAdminSupport(
            ChatAgentApi agents,
            ChatSessionQueryApi sessions,
            ChatTranslationApi translations,
            ChatTranslateLimiter translateLimiter,
            JsonMapper json,
            AdminAccountApi accounts,
            AuditApi audit,
            AdminIdempotency idempotency,
            FeatureFlags flags,
            StaffSessionQuery staffSessions,
            Clock clock) {
        this.agents = agents;
        this.sessions = sessions;
        this.translations = translations;
        this.translateLimiter = translateLimiter;
        this.json = json;
        this.accounts = accounts;
        this.audit = audit;
        this.idempotency = idempotency;
        this.flags = flags;
        this.staffSessions = staffSessions;
        this.clock = clock;
    }

    boolean enabled() {
        return flags.isOn(FLAG);
    }

    /** 接待动作（上线、接起、接管、发消息、转交、下行连接）在开关关着时拒绝；看历史、结束、清待跟进与设置照常。 */
    void requireEnabled() {
        if (!enabled()) {
            throw new BizException(ChatError.CHAT_DISABLED);
        }
    }

    /** 路径里的会话号：不是数字按未找到。 */
    static long sessionId(String id) {
        try {
            long v = Long.parseLong(id);
            if (v > 0) {
                return v;
            }
        } catch (NumberFormatException e) {
            // 落到下面
        }
        throw new BizException(ChatError.CHAT_NOT_FOUND);
    }

    ChatAgentSessionView find(long sessionId) {
        return sessions.find(sessionId).orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
    }

    ChatDeskSession dto(ChatAgentSessionView v, SessionPrincipal me) {
        return ChatDeskSession.of(
                v,
                me.hasPermission(Permissions.CHAT_AGENT)
                        ? agents.actions(v, me.accountId()).stream().sorted().toList()
                        : Set.of());
    }

    /** 写操作：Idempotency-Key 重放 + 成功后写审计；返回最新的会话（不含正文）。 */
    ChatDeskSession write(
            HttpServletRequest http,
            String action,
            long sessionId,
            String idempotencyKey,
            Map<String, Object> detail,
            Runnable call) {
        SessionPrincipal me = Auth.admin(http);
        Map<String, Object> body = new HashMap<>(detail);
        body.put("sessionId", Long.toString(sessionId));
        return idempotency.run(
                "admin:" + me.accountId(),
                "chat.admin." + action,
                idempotencyKey,
                new TreeMap<>(body),
                ChatDeskSession.class,
                () -> {
                    call.run();
                    recordDone(http, me, action, TARGET, Long.toString(sessionId), detail);
                    return dto(find(sessionId), me);
                });
    }

    /** 已生效的写操作的审计：写不上打 ERROR（日志告警），不影响结果。 */
    void recordDone(
            HttpServletRequest http,
            SessionPrincipal me,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail) {
        try {
            record(http, me, action, targetType, targetId, detail);
        } catch (RuntimeException e) {
            log.error(
                    "chat admin audit not written: action={} target={} staff={} detail={}",
                    action,
                    targetId,
                    me.accountId(),
                    detail,
                    e);
        }
    }

    private void record(
            HttpServletRequest http,
            SessionPrincipal me,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                SessionPrincipal.ADMIN,
                me.accountId(),
                MerchantApi.SELF_SELLER_ID,
                action,
                targetType,
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }

    /** 看原文：会话不存在 404；看自己没接待过的先写审计（写不上就不给看）。 */
    ChatAgentSessionView openTranscript(HttpServletRequest http, long sessionId) {
        return openTranscript(http, sessionId, null);
    }

    /** @param opportunityNo 从哪条商机看的；不是从商机看为 null */
    ChatAgentSessionView openTranscript(HttpServletRequest http, long sessionId, String opportunityNo) {
        SessionPrincipal me = Auth.admin(http);
        ChatAgentSessionView v = find(sessionId);
        long window = clock.instant().getEpochSecond() / VIEW_WINDOW.toSeconds();
        String viewKey = "chat-tv:" + me.accountId() + ":" + sessionId + ":" + window;
        if (!viewed.contains(viewKey) && !sessions.served(sessionId, me.accountId())) {
            audit.record(new AuditApi.AuditRecordCommand(
                    viewKey,
                    SessionPrincipal.ADMIN,
                    me.accountId(),
                    MerchantApi.SELF_SELLER_ID,
                    VIEW_ACTION,
                    TARGET,
                    Long.toString(sessionId),
                    opportunityNo == null
                            ? Map.of("sessionNo", v.sessionNo())
                            : Map.of("sessionNo", v.sessionNo(), "opportunityNo", opportunityNo),
                    null,
                    http.getRemoteAddr()));
            remember(window, viewKey);
        }
        return v;
    }

    /** 已写过的窗口记在本进程，轮询不必每次撞库里的唯一键；换窗口或太多就清空（最多多撞一次）。 */
    private void remember(long window, String viewKey) {
        if (viewedWindow.getAndSet(window) != window || viewed.size() >= VIEWED_MAX) {
            viewed.clear();
        }
        viewed.add(viewKey);
    }

    /** 在请求线程之外复核：登录会话还在、还是同一名员工、还有看会话的权限、开关还开着。 */
    BooleanSupplier stillAllowed(HttpServletRequest http) {
        long accountId = Auth.admin(http).accountId();
        HttpSession s = http.getSession(false);
        if (s == null) {
            throw new BizException(CommonError.COMMON_UNAUTHENTICATED);
        }
        String id = s.getId();
        return () -> enabled()
                && staffSessions
                        .find(id)
                        .filter(p -> p.accountId() == accountId)
                        .filter(p ->
                                p.hasPermission(Permissions.CHAT_AGENT) || p.hasPermission(Permissions.CHAT_MANAGE))
                        .isPresent();
    }

    /** 原文与会话；调用前须先 {@link #openTranscript}。 */
    ResponseEntity<ChatDeskTranscript> transcript(HttpServletRequest http, long sessionId, int after, int limit) {
        List<ChatDeskMessage> items = messages(sessions.messages(sessionId, after, limit));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ChatDeskTranscript(items, dto(find(sessionId), Auth.admin(http))));
    }

    /** 全部版本的总结；调用前须先 {@link #openTranscript}。 */
    ResponseEntity<ChatDeskSummaries> summaries(long sessionId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ChatDeskSummaries(sessions.summaries(sessionId).stream()
                        .map(s -> ChatDeskSummary.of(s, json))
                        .toList()));
    }

    /** 补译（调模型，不在事务里；同一会话 10 秒一次）；调用前须先 {@link #openTranscript}。 */
    ResponseEntity<ChatDeskMessages> translate(long sessionId) {
        translateLimiter.check(sessionId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ChatDeskMessages(messages(translations.translateRecent(sessionId))));
    }

    private List<ChatDeskMessage> messages(List<ChatMessageView> list) {
        Names names = names();
        return list.stream().map(names::message).toList();
    }

    Names names() {
        return new Names();
    }

    /** 员工名字，同一次处理里每人只查一次；账号已删按没有名字。 */
    final class Names {

        private final Map<Long, String> cache = new HashMap<>();

        String of(Long accountId) {
            if (accountId == null) {
                return null;
            }
            return cache.computeIfAbsent(accountId, id -> {
                try {
                    return accounts.getAccount(id).name();
                } catch (BizException e) {
                    return null;
                }
            });
        }

        ChatDeskMessage message(ChatMessageView m) {
            return ChatDeskMessage.of(m, of(m.agentId()));
        }
    }

    <T> T idempotent(HttpServletRequest http, String action, String key, Object body, Class<T> type, Supplier<T> call) {
        return idempotency.run("admin:" + Auth.admin(http).accountId(), "chat.admin." + action, key, body, type, call);
    }
}
