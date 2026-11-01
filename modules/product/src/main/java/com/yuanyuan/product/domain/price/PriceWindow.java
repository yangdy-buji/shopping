package com.yuanyuan.product.domain.price;

import java.time.Instant;

/** 价格生效窗口 [startAt, endAt)，空表示不限（价格模型 PriceWindow）。 */
public record PriceWindow(Instant startAt, Instant endAt) {

    public boolean contains(Instant t) {
        return (startAt == null || !t.isBefore(startAt)) && (endAt == null || t.isBefore(endAt));
    }

    /** 两个半开区间是否相交。 */
    public boolean overlaps(PriceWindow other) {
        boolean startsBeforeOtherEnds = other.endAt == null || startAt == null || startAt.isBefore(other.endAt);
        boolean otherStartsBeforeEnd = endAt == null || other.startAt == null || other.startAt.isBefore(endAt);
        return startsBeforeOtherEnds && otherStartsBeforeEnd;
    }
}
