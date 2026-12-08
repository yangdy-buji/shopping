package com.yuanyuan.notification.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 站内信（通知与统计 §6；一期收尾 A3，设计变更 iteration-4 #311–#313）。调用方：web-buyer 消息中心与顶栏未读角标。
 * 只能读写 recipientType + recipientId 自己的消息；保留 180 天。
 */
public interface InboxApi {

    PageResult<InboxMessageView> list(String recipientType, long recipientId, boolean unreadOnly, PageQuery page);

    long unreadCount(String recipientType, long recipientId);

    /** 站内信分类（消息中心页签，cn-#56）。 */
    List<String> CATEGORIES = List.of("TRANSACTIONAL", "MARKETING");

    /** 按分类筛选的列表（cn-#56）；category 为 null 时不筛选，取值见 {@link #CATEGORIES}。 */
    PageResult<InboxMessageView> list(
            String recipientType, long recipientId, boolean unreadOnly, String category, PageQuery page);

    /** 按分类的未读数（cn-#56）；category 为 null 时等同 {@link #unreadCount(String, long)}。 */
    long unreadCount(String recipientType, long recipientId, String category);

    /** 单条消息（cn-#56）；不属于该收件人或不存在时为空，不改已读状态。 */
    Optional<InboxMessageView> get(String recipientType, long recipientId, long messageId);

    /** 标记已读；只影响属于该收件人的未读消息，返回实际标记条数。messageIds 为空时等同全部已读。 */
    int markRead(String recipientType, long recipientId, List<Long> messageIds);

    int markAllRead(String recipientType, long recipientId);

    /** 按分类全部已读（cn-#58）；category 为 null 时等同 {@link #markAllRead(String, long)}。 */
    default int markAllRead(String recipientType, long recipientId, String category) {
        return markAllRead(recipientType, recipientId);
    }

    /** @param link 站内相对路径（如 /orders/S…），可为空字符串 */
    record InboxMessageView(
            long id, String category, String title, String body, String link, Instant createdAt, boolean read) {}
}
