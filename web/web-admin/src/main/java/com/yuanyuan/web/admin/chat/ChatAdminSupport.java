package com.yuanyuan.web.admin.chat;

import com.yuanyuan.chat.api.ChatAgentApi;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffSessionQuery;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskMessage;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSession;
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
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 坐席台接口的公共部分：权限、开关、写操作（幂等 + 审计）、看原文的审计、员工名字。
 *
 * <p>不把领域调用包进外层事务：接起要先在自己的事务里做读时判定（被拒也不回滚），外层事务里先有一致性读还会让接待上限按旧快照判。
 * 处理留痕由 {@code chat_event} 与业务同事务写；后台审计在领域调用成功之后单独写。
 */
@Component
class ChatAdminSupport {

    static final String FLAG = "chat.enabled";
    static final String VIEW_ACTION = "chat:transcript:view";
    private static final String TARGET = "chat_session";

    /** 同一员工看同一会话，这个窗口内只记一条（轮询与重连不刷屏）。 */
    static final Duration VIEW_WINDOW = Duration.ofMinutes(10);

    private final ChatAgentApi agents;
    private final ChatSessionQueryApi sessions;
    private final AdminAccountApi accounts;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;
    private final FeatureFlags flags;
    private final StaffSessionQuery staffSessions;
    private final Clock clock;

    ChatAdminSupport(
            ChatAgentApi agents,
            ChatSessionQueryApi sessions,
            AdminAccountApi accounts,
            AuditApi audit,
            AdminIdempotency idempotency,
            FeatureFlags flags,
            StaffSessionQuery staffSessions,
            Clock clock) {
        this.agents = agents;
        this.sessions = sessions;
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
                    record(http, me, action, TARGET, Long.toString(sessionId), detail);
                    return dto(find(sessionId), me);
                });
    }

    void record(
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
        SessionPrincipal me = Auth.admin(http);
        ChatAgentSessionView v = find(sessionId);
        if (!sessions.served(sessionId, me.accountId())) {
            audit.record(new AuditApi.AuditRecordCommand(
                    "chat-tv:" + me.accountId() + ":" + sessionId + ":"
                            + clock.instant().getEpochSecond() / VIEW_WINDOW.toSeconds(),
                    SessionPrincipal.ADMIN,
                    me.accountId(),
                    MerchantApi.SELF_SELLER_ID,
                    VIEW_ACTION,
                    TARGET,
                    Long.toString(sessionId),
                    Map.of("sessionNo", v.sessionNo()),
                    null,
                    http.getRemoteAddr()));
        }
        return v;
    }

    /** 在请求线程之外复核：登录会话还在、还是同一名员工、还有看会话的权限、开关还开着。 */
    BooleanSupplier stillAllowed(HttpServletRequest http) {
        long accountId = Auth.admin(http).accountId();
        HttpSession s = http.getSession(false);
        String id = s.getId();
        return () -> enabled()
                && staffSessions
                        .find(id)
                        .filter(p -> p.accountId() == accountId)
                        .filter(p ->
                                p.hasPermission(Permissions.CHAT_AGENT) || p.hasPermission(Permissions.CHAT_MANAGE))
                        .isPresent();
    }

    List<ChatDeskMessage> messages(List<ChatMessageView> list) {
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
