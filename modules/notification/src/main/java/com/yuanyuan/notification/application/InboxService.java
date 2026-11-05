package com.yuanyuan.notification.application;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.notification.api.InboxApi;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
import com.yuanyuan.notification.infrastructure.InboxMapper;
import com.yuanyuan.notification.infrastructure.InboxMessageRow;
import com.yuanyuan.notification.infrastructure.PreferenceMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 站内信查询与已读（变更 iteration-4 #313）。 */
@Service
class InboxService implements InboxApi, NotificationPrivacyApi {

    private final InboxMapper inbox;
    private final PreferenceMapper preferences;
    private final Clock clock;
    private final SyncRetryPayloads retryPayloads;

    InboxService(
            InboxMapper inbox, PreferenceMapper preferences, Clock clock, SyncRetryPayloads retryPayloads) {
        this.inbox = inbox;
        this.preferences = preferences;
        this.clock = clock;
        this.retryPayloads = retryPayloads;
    }

    @Override
    public PageResult<InboxMessageView> list(
            String recipientType, long recipientId, boolean unreadOnly, PageQuery page) {
        PageQuery p = page == null ? new PageQuery(1, 20) : page;
        long total = inbox.count(recipientType, recipientId, unreadOnly);
        List<InboxMessageView> items = total == 0
                ? List.of()
                : inbox
                        .page(recipientType, recipientId, unreadOnly, p.size(), (long) (p.page() - 1) * p.size())
                        .stream()
                        .map(InboxService::view)
                        .toList();
        return new PageResult<>(items, total, p.page(), p.size());
    }

    @Override
    public long unreadCount(String recipientType, long recipientId) {
        return inbox.count(recipientType, recipientId, true);
    }

    @Override
    public int markRead(String recipientType, long recipientId, List<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return markAllRead(recipientType, recipientId);
        }
        List<Long> ids = messageIds.stream().distinct().limit(200).toList();
        return inbox.markRead(recipientType, recipientId, ids, now());
    }

    @Override
    public int markAllRead(String recipientType, long recipientId) {
        return inbox.markAllRead(recipientType, recipientId, now());
    }

    @Override
    public List<InboxMessageView> exportInbox(String recipientType, long recipientId) {
        return inbox.page(recipientType, recipientId, false, 1000, 0).stream()
                .map(InboxService::view)
                .toList();
    }

    @Override
    public List<PreferenceExport> exportPreferences(String recipientType, long recipientId) {
        return preferences.findByRecipient(recipientType, recipientId).stream()
                .map(r -> new PreferenceExport(
                        r.category,
                        r.channel,
                        Boolean.TRUE.equals(r.optedIn),
                        r.consentSource,
                        r.updatedAt == null ? null : r.updatedAt.toInstant(ZoneOffset.UTC)))
                .toList();
    }

    @Override
    @Transactional
    public int erase(String recipientType, long recipientId) {
        return inbox.deleteAll(recipientType, recipientId)
                + preferences.deleteAll(recipientType, recipientId)
                + retryPayloads.eraseRecipient(recipientType, recipientId);
    }

    static InboxMessageView view(InboxMessageRow r) {
        return new InboxMessageView(
                r.id,
                r.category,
                r.title,
                r.body,
                r.link == null ? "" : r.link,
                r.createdAt == null ? null : r.createdAt.toInstant(ZoneOffset.UTC),
                r.readAt != null);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
