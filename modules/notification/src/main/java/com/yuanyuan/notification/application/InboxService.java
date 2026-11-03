package com.yuanyuan.notification.application;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.notification.api.InboxApi;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
import com.yuanyuan.notification.infrastructure.InboxMapper;
import com.yuanyuan.notification.infrastructure.InboxMessageRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Service;

/** 站内信查询与已读（变更 iteration-4 #313）。 */
@Service
class InboxService implements InboxApi, NotificationPrivacyApi {

    private final InboxMapper inbox;
    private final Clock clock;

    InboxService(InboxMapper inbox, Clock clock) {
        this.inbox = inbox;
        this.clock = clock;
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
    public int erase(String recipientType, long recipientId) {
        return inbox.deleteAll(recipientType, recipientId);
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
