package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatPrivacyApi;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.chat.infrastructure.ChatVisitorRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 匿名化与留存删除；逐条会话一个事务，中途失败重跑即可。 */
@Service
class ChatPrivacy implements ChatPrivacyApi {

    private static final int ROUNDS = 3;

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatVisitorRepository visitors;
    private final ChatWriter writer;
    private final ChatTime time;
    private final TransactionTemplate tx;

    ChatPrivacy(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatVisitorRepository visitors,
            ChatWriter writer,
            ChatTime time,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.messages = messages;
        this.visitors = visitors;
        this.writer = writer;
        this.time = time;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public int anonymizeContact(long contactId) {
        return anonymizeContact(contactId, null);
    }

    /**
     * @param onlyOwnOr null = 名下全清；非空（留存到期）= 由别的联系人提交过询盘、又不在这个集合里的，只解除归属
     */
    int anonymizeContact(long contactId, Set<Long> onlyOwnOr) {
        // 没有锁行 = 从没聊过天（建会话、绑定之前一定先建锁行，之后的会看到联系人已失效）
        if (sessions.hasContactLock(contactId)) {
            // 先拿联系人锁并作废凭证：进行中的建会话 / 绑定要么已提交（下面看得到），要么拿到锁后发现联系人已失效而放弃
            tx.executeWithoutResult(s -> {
                sessions.lockContact(contactId);
                visitors.deleteOfContact(contactId);
            });
        }
        int n = 0;
        RuntimeException failed = null;
        for (int round = 0; round < ROUNDS; round++) {
            // 匿名化期间又冒出来的、上一轮没成的，再补一轮
            List<Long> ids = sessions.idsOfContact(contactId);
            if (ids.isEmpty()) {
                return n;
            }
            failed = null;
            for (Long id : ids) {
                try {
                    if (clearOwned(id, contactId, onlyOwnOr)) {
                        n++;
                    }
                } catch (RuntimeException e) {
                    failed = e;
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
        return n;
    }

    private boolean clearOwned(long sessionId, long contactId, Set<Long> onlyOwnOr) {
        if (onlyOwnOr == null || onlyOwnOr.contains(sessionId)) {
            return anonymizeSession(sessionId);
        }
        return Boolean.TRUE.equals(tx.execute(s -> sessions.lock(sessionId)
                .filter(r -> r.anonymizedAt == null)
                .map(r -> {
                    if (r.linkedContactId == null || r.linkedContactId == contactId) {
                        anonymize(r);
                        return true;
                    }
                    r.contactId = null;
                    writer.save(r);
                    return false;
                })
                .orElse(false)));
    }

    @Override
    public boolean anonymizeSession(long sessionId) {
        return Boolean.TRUE.equals(tx.execute(s -> sessions.lock(sessionId)
                .filter(r -> r.anonymizedAt == null)
                .map(r -> {
                    anonymize(r);
                    return true;
                })
                .orElse(false)));
    }

    private void anonymize(ChatSessionRow r) {
        LocalDateTime now = time.now();
        messages.anonymize(r.id);
        if (!r.closed()) {
            r.status = ChatSessionStatus.CLOSED.name();
            r.closedAt = now;
            r.closeReason = "PRIVACY";
        }
        r.visitorId = null;
        r.contactId = null;
        r.linkedContactId = null;
        r.page = null;
        r.listingSlug = null;
        r.listSlugs = null;
        r.agentId = null;
        r.agentName = null;
        r.unansweredSince = null;
        r.waitDeadlineAt = null;
        r.reopenUntil = null;
        r.needsFollowup = false;
        r.followupReason = null;
        r.followupAt = null;
        r.followupMailDue = null;
        r.anonymizedAt = now;
        writer.event(r, "ANONYMIZED", null, Actor.SYSTEM);
        writer.save(r);
    }

    /** 到期的匿名会话整条删除；锁行后复核（刚有新消息、刚登录或刚提交联系方式的不删）。 */
    boolean deleteAnonymous(long sessionId, LocalDateTime cutoff) {
        return Boolean.TRUE.equals(tx.execute(s -> sessions.lock(sessionId)
                .filter(r -> r.anonymizedAt == null
                        && r.opportunityNo == null
                        && r.contactId == null
                        && r.lastActivityAt.isBefore(cutoff))
                .map(r -> {
                    messages.deleteAll(r.id);
                    sessions.delete(r.id);
                    return true;
                })
                .orElse(false)));
    }

    /** 到期的登录过而没有商机的会话匿名化；锁行后复核（刚提交了联系方式的随商机，不在这里处理）。 */
    boolean anonymizeExpired(long sessionId, LocalDateTime cutoff) {
        return Boolean.TRUE.equals(tx.execute(s -> sessions.lock(sessionId)
                .filter(r -> r.anonymizedAt == null && r.opportunityNo == null && r.lastActivityAt.isBefore(cutoff))
                .map(r -> {
                    anonymize(r);
                    return true;
                })
                .orElse(false)));
    }

    List<Long> anonymousBefore(LocalDateTime cutoff, int limit) {
        return sessions.anonymousBefore(cutoff, limit);
    }

    List<Long> contactOnlyBefore(LocalDateTime cutoff, int limit) {
        return sessions.contactOnlyBefore(cutoff, limit);
    }

    void deleteExpiredVisitors(LocalDateTime now, int limit) {
        visitors.deleteExpired(now, limit);
    }
}
