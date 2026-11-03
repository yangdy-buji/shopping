package com.yuanyuan.notification.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 站内信（通知与统计 §6；一期收尾 A3，设计变更 iteration-4 #311–#313）。调用方：web-buyer 消息中心与顶栏未读角标。
 * 只能读写 recipientType + recipientId 自己的消息；保留 180 天。
 */
public interface InboxApi {

    PageResult<InboxMessageView> list(String recipientType, long recipientId, boolean unreadOnly, PageQuery page);

    long unreadCount(String recipientType, long recipientId);

    /** 标记已读；只影响属于该收件人的未读消息，返回实际标记条数。messageIds 为空时等同全部已读。 */
    int markRead(String recipientType, long recipientId, List<Long> messageIds);

    int markAllRead(String recipientType, long recipientId);

    /** @param link 站内相对路径（如 /orders/S…），可为空字符串 */
    record InboxMessageView(
            long id, String category, String title, String body, String link, Instant createdAt, boolean read) {}
}
