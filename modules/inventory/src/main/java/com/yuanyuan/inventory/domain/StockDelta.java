package com.yuanyuan.inventory.domain;

import java.math.BigDecimal;

/** 一次库存变动的四个数量增量（可售、预占、已扣减未出库、残次）。 */
public record StockDelta(BigDecimal available, BigDecimal locked, BigDecimal committed, BigDecimal defective) {

    public static final StockDelta ZERO =
            new StockDelta(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

    /** 预占：available − n、locked + n。 */
    public static StockDelta lock(BigDecimal n) {
        return new StockDelta(n.negate(), n, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /** 释放预占：available + n、locked − n。 */
    public static StockDelta unlock(BigDecimal n) {
        return new StockDelta(n, n.negate(), BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /** 支付确认扣减：locked − n、committed + n。 */
    public static StockDelta deduct(BigDecimal n) {
        return new StockDelta(BigDecimal.ZERO, n.negate(), n, BigDecimal.ZERO);
    }

    /** 出库：committed − n。 */
    public static StockDelta ship(BigDecimal n) {
        return new StockDelta(BigDecimal.ZERO, BigDecimal.ZERO, n.negate(), BigDecimal.ZERO);
    }

    /** 未发货仅退款：committed − n，货回到可售或残次。 */
    public static StockDelta releaseCommitted(BigDecimal n, boolean resellable) {
        return resellable
                ? new StockDelta(n, BigDecimal.ZERO, n.negate(), BigDecimal.ZERO)
                : new StockDelta(BigDecimal.ZERO, BigDecimal.ZERO, n.negate(), n);
    }

    /** 退货入仓：可售或残次 + n。 */
    public static StockDelta returnInbound(BigDecimal n, boolean resellable) {
        return resellable ? available(n) : defective(n);
    }

    /** 补发扣减：available − n、committed + n。 */
    public static StockDelta reshipDeduct(BigDecimal n) {
        return new StockDelta(n.negate(), BigDecimal.ZERO, n, BigDecimal.ZERO);
    }

    public static StockDelta available(BigDecimal n) {
        return new StockDelta(n, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    public static StockDelta defective(BigDecimal n) {
        return new StockDelta(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, n);
    }

    public StockDelta plus(StockDelta o) {
        return new StockDelta(
                available.add(o.available),
                locked.add(o.locked),
                committed.add(o.committed),
                defective.add(o.defective));
    }
}
