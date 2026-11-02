package com.yuanyuan.aftersale.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * 强制退款复核记录状态（aftersale_force_refund_review.status，迭代 4 #123）：只从 PENDING 按版本迁移到 APPROVED / REJECTED；
 * 未超过阈值直接执行的记 AUTO_APPROVED。api 的 ForceRefundReviewView.status 仍为字符串（契约不变）。
 */
public enum ForceRefundReviewStatus {
    PENDING,
    APPROVED,
    REJECTED,
    AUTO_APPROVED;

    public static Optional<ForceRefundReviewStatus> parse(String value) {
        return value == null
                ? Optional.empty()
                : Arrays.stream(values()).filter(s -> s.name().equals(value)).findFirst();
    }
}
