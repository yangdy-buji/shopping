package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 售后单列表行（买家、管理后台队列与客服侧栏聚合共用）。
 *
 * @param policyIn 政策内（自动批准）
 * @param riskFlag DEST_MISMATCH / TRACKING_REUSED，正常为空
 */
public record AftersaleSummaryView(
        String aftersaleNo,
        String orderNo,
        AftersaleType type,
        AftersaleStatus status,
        Initiator initiator,
        String reasonCode,
        Money applyAmount,
        Money refundTotal,
        AftersaleRefundStatus refundStatus,
        String firstItemTitle,
        Instant createdAt,
        Instant nodeDeadlineAt,
        boolean policyIn,
        String riskFlag) {}
