package com.yuanyuan.notification.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;

/**
 * 发送日志查询（通知与统计 searchLog，管理后台 #15；变更 iteration-5 #530）。客诉排查用：日志不存正文与明文地址，按邮箱查时在这里按发送时同样的规则取哈希。
 * 调用方（web-admin，权限 notification:log）记审计。
 */
public interface NotificationLogApi {

    PageResult<SendLogView> search(SendLogQuery query, PageQuery page);

    /** 条件都可空，至少填一个才查（防止无条件翻 2 年的数据）。 */
    record SendLogQuery(
            String email,
            String recipientType,
            Long recipientId,
            String messageNo,
            String eventId,
            String templateCode,
            String status,
            Instant from,
            Instant to) {}

    /** @param addressHashPrefix 地址哈希前 8 位：足够核对两条日志是否同一地址，还原不出地址 */
    record SendLogView(
            String messageNo,
            String eventId,
            String templateCode,
            int templateVersion,
            String templateLocale,
            String channel,
            String recipientType,
            String recipientId,
            String addressHashPrefix,
            String status,
            String provider,
            String errorCode,
            int retryCount,
            Instant createdAt,
            Instant updatedAt) {}
}
