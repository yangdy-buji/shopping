package com.yuanyuan.trade.api;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 子单状态；通用语义为 待支付 → 待履约 → 已履约 → 已完成 / 已关闭（交易“订单状态机”；专题“交易状态机与钱货一致性”§3）。
 * 状态变更先由聚合根校验迁移是否合法，再由仓储用条件更新（WHERE status + version）落库。
 */
public enum OrderStatus {
    WAIT_PAY,
    WAIT_SHIP,
    SHIPPED,
    COMPLETED,
    CLOSED;

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED = Map.of(
            WAIT_PAY, EnumSet.of(WAIT_SHIP, CLOSED),
            // CLOSED：未发货仅退款全额退完
            WAIT_SHIP, EnumSet.of(SHIPPED, CLOSED),
            // CLOSED：仅买家获得价值前的全额退款（商家配送无揽收、券码未核销、凭证未查看）
            SHIPPED, EnumSet.of(COMPLETED, CLOSED),
            // 交付后全额退款只改 refund_status
            COMPLETED, EnumSet.noneOf(OrderStatus.class),
            CLOSED, EnumSet.noneOf(OrderStatus.class));

    public boolean canTransitTo(OrderStatus target) {
        return ALLOWED.get(this).contains(target);
    }

    public boolean isTerminal() {
        return this == CLOSED;
    }
}
