package com.yuanyuan.events.product;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 已发布的评价下线（review-events；迭代 5 切片 5B）：买家删除、举报成立、隐私删除。订阅方：搜索（按款重建评分）。
 * 设计字段之外追加 familyId（搜索按款重建，变更 iteration-5 #41）。bizNo = reviewId。
 *
 * @param reason BUYER_DELETED / REPORT_UPHELD / PRIVACY / REJECTED
 */
public record ReviewRemoved(
        String eventId, String bizNo, Instant occurredAt, long reviewId, long productId, long familyId, String reason)
        implements DomainEvent {}
