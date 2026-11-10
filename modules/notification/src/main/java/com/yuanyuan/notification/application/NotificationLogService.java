package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationLogApi;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SendLogRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link NotificationLogApi} 实现（变更 iteration-5 #530）。 */
@Service
class NotificationLogService implements NotificationLogApi {

    private final SendLogMapper logs;

    NotificationLogService(SendLogMapper logs) {
        this.logs = logs;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<SendLogView> search(SendLogQuery q, PageQuery page) {
        boolean any = notBlank(q.email())
                || q.recipientId() != null
                || notBlank(q.messageNo())
                || notBlank(q.eventId())
                || notBlank(q.templateCode());
        if (!any) {
            throw new BizException(
                    NotificationError.NOTIFY_LOG_QUERY_INVALID,
                    MessageText.variant(NotificationError.NOTIFY_LOG_QUERY_INVALID, "criteria"));
        }
        long total = logs.selectCount(filter(q));
        QueryWrapper<SendLogRow> w = filter(q)
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("LIMIT " + page.size() + " OFFSET " + page.offset());
        return new PageResult<>(
                logs.selectList(w).stream().map(NotificationLogService::view).toList(),
                total,
                page.page(),
                page.size());
    }

    /** 本项目没有装 MyBatis-Plus 分页插件：计数与取页分两条。 */
    private static QueryWrapper<SendLogRow> filter(SendLogQuery q) {
        QueryWrapper<SendLogRow> w = new QueryWrapper<>();
        w.eq(
                        notBlank(q.email()),
                        "address_hash",
                        notBlank(q.email())
                                ? NotificationSendService.addressHash(MessageChannel.EMAIL, q.email())
                                : null)
                .eq(notBlank(q.recipientType()), "recipient_type", q.recipientType())
                .eq(q.recipientId() != null, "recipient_id", q.recipientId())
                .eq(notBlank(q.messageNo()), "message_no", q.messageNo())
                .eq(notBlank(q.eventId()), "event_id", q.eventId())
                .eq(notBlank(q.templateCode()), "template_code", q.templateCode())
                .eq(notBlank(q.status()), "status", q.status())
                .ge(q.from() != null, "created_at", utc(q.from()))
                .lt(q.to() != null, "created_at", utc(q.to()));
        return w;
    }

    private static SendLogView view(SendLogRow r) {
        return new SendLogView(
                r.messageNo,
                r.eventId,
                r.templateCode,
                r.templateVersion,
                r.templateLocale,
                r.channel,
                r.recipientType,
                String.valueOf(r.recipientId),
                r.addressHash == null ? "" : r.addressHash.substring(0, Math.min(8, r.addressHash.length())),
                r.status,
                r.provider,
                r.errorCode,
                r.retryCount == null ? 0 : r.retryCount,
                r.createdAt == null ? null : r.createdAt.toInstant(ZoneOffset.UTC),
                r.updatedAt == null ? null : r.updatedAt.toInstant(ZoneOffset.UTC));
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
