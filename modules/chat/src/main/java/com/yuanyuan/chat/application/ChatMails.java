package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatContactDirectory;
import com.yuanyuan.chat.api.ChatContactDirectory.ContactAddress;
import com.yuanyuan.chat.domain.ChatIdentity;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 聊天邮件（模板变量约定见 V202612229462）。先条件更新认领再发，不在事务里发信；临时故障由发信侧按载荷重投。 */
@Component
class ChatMails {

    private static final Logger log = LoggerFactory.getLogger(ChatMails.class);
    private static final int BATCH = 50;
    private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'");

    /** 只管最近的坐席回复：停机很久后恢复，不给早就过去的对话补发。 */
    private static final Duration OFFLINE_LOOKBACK = Duration.ofDays(2);

    private static final Duration WARN_EVERY = Duration.ofMinutes(10);

    private final ChatSessionRepository sessions;
    private final ChatStaff staff;
    private final ObjectProvider<ChatContactDirectory> contacts;
    private final NotificationSendApi sender;
    private final ChatSettings settings;
    private final ChatTime time;
    private final String adminBaseUrl;
    private final String publicUrl;
    private volatile long lastNobodyWarn;

    ChatMails(
            ChatSessionRepository sessions,
            ChatStaff staff,
            ObjectProvider<ChatContactDirectory> contacts,
            NotificationSendApi sender,
            ChatSettings settings,
            ChatTime time,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl,
            @Value("${shop.b2b.public-url:}") String publicUrl,
            @Value("${shop.b2b.site-url:}") String siteUrl) {
        this.sessions = sessions;
        this.staff = staff;
        this.contacts = contacts;
        this.sender = sender;
        this.settings = settings;
        this.time = time;
        this.adminBaseUrl = adminBaseUrl.replaceAll("/+$", "");
        this.publicUrl = (publicUrl.isBlank() ? siteUrl : publicUrl).replaceAll("/+$", "");
    }

    /** 留言待处理：同一会话 10 分钟最多一封；期间的新留言等间隔到了合并成下一封。 */
    void sendPending() {
        LocalDateTime now = time.now();
        List<ChatSessionRow> due = sessions.followupMailDue(now, now.minus(settings.pendingMailGap()), BATCH);
        if (due.isEmpty()) {
            return;
        }
        List<ChatStaff.Staff> to = staff.mailTo();
        if (to.isEmpty()) {
            // 不认领：有了坐席再发；每 10 分钟提醒一次
            long at = System.nanoTime();
            if (lastNobodyWarn == 0 || at - lastNobodyWarn >= WARN_EVERY.toNanos()) {
                lastNobodyWarn = at;
                log.warn("chat messages are waiting but no staff can be notified: sessions={}", due.size());
            }
            return;
        }
        for (ChatSessionRow r : due) {
            if (!sessions.claimFollowupMail(r.id, r.followupMailDue, now)) {
                continue;
            }
            JobRound.item();
            Map<String, String> v = Map.of(
                    "sessionNo",
                    ChatNumbers.sessionNo(r.id),
                    "waitingSince",
                    UTC_TIME.format(r.followupMailDue),
                    "chatUrl",
                    adminBaseUrl + "/chat/desk?session=" + r.id);
            for (ChatStaff.Staff s : to) {
                try {
                    sender.sendNow(
                            new SendNowCommand(
                                    "chat-pending:" + r.id + ":"
                                            + ChatTime.instant(r.followupMailDue)
                                                    .toEpochMilli(),
                                    "B2B_STAFF_MESSAGE_PENDING",
                                    "EMAIL",
                                    "ADMIN",
                                    s.id(),
                                    s.email(),
                                    v),
                            SendOptions.of(ChatIdentity.CODE, "en-US"));
                } catch (RuntimeException e) {
                    failed("pending", r.id, e);
                }
            }
        }
    }

    /** 坐席回复而买家已离线：联系人已验证邮箱、离线满 5 分钟、30 分钟去重。没有联系人目录的实现时不动。 */
    void sendOffline() {
        ChatContactDirectory directory = contacts.getIfAvailable();
        if (directory == null) {
            return;
        }
        LocalDateTime now = time.now();
        for (ChatSessionRow r : sessions.offlineReplies(
                now.minus(settings.offlineAfter()),
                now.minus(settings.offlineMailGap()),
                now.minus(OFFLINE_LOOKBACK),
                BATCH)) {
            JobRound.item();
            try {
                Optional<ContactAddress> a = directory
                        .find(r.contactId)
                        .filter(x ->
                                x.verified() && x.email() != null && !x.email().isBlank());
                // 没有可用邮箱也记为已处理，免得每轮再查
                if (!sessions.claimOfflineMail(r.id, r.offlineMailSeq, r.lastAgentSeq, a.isPresent() ? now : null)
                        || a.isEmpty()) {
                    continue;
                }
                String locale = "zh-CN".equals(a.get().locale()) ? "zh-CN" : "en-US";
                sender.sendNow(
                        new SendNowCommand(
                                "chat-offline:" + r.id + ":" + r.lastAgentSeq,
                                "B2B_CHAT_REPLY_OFFLINE",
                                "EMAIL",
                                "B2B_CONTACT",
                                r.contactId,
                                a.get().email(),
                                Map.of(
                                        "accountUrl",
                                        publicUrl + ("zh-CN".equals(locale) ? "/zh/account" : "/account"))),
                        new SendOptions(ChatIdentity.CODE, locale, settings.replyTo()));
            } catch (RuntimeException e) {
                failed("offline", r.id, e);
            }
        }
    }

    private static void failed(String kind, long sessionId, RuntimeException e) {
        JobRound.itemFailed();
        log.warn(
                "chat mail failed, kind={} session={} cause={}",
                kind,
                sessionId,
                e.getClass().getSimpleName());
    }
}
