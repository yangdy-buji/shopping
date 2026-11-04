package com.yuanyuan.events.search;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 内容页发布（cms-events，系统交互 §5；变更 iteration-5 #245）。bizNo = slug。一期只发布 HELP 页（materialChange 恒为 false，
 * 没有 POLICY_UPDATE 群发）；买家端页面缓存按 60 秒过期，不消费本事件。
 */
public record CmsPagePublished(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String slug,
        int versionNo,
        boolean materialChange,
        Instant effectiveAt)
        implements DomainEvent {}
