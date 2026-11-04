package com.yuanyuan.trade.infrastructure;

import java.time.LocalDateTime;

/** 购物车最近更新时间（弃购邮件候选）。 */
public class CartMetaTimeRow {
    public Long userId;
    public LocalDateTime updatedAt;
}
