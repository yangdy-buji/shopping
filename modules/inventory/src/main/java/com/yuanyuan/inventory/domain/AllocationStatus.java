package com.yuanyuan.inventory.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.inventory.api.InventoryError;
import java.util.Arrays;

/** 订单行分配状态（order_allocation.status）。 */
public enum AllocationStatus {
    LOCKED,
    DEDUCTED,
    SHIPPED,
    RELEASED,
    REALLOCATED;

    /** 当前状态不在允许集合内则抛 INV_ALLOCATION_STATE。 */
    public void require(AllocationStatus... allowed) {
        if (Arrays.stream(allowed).noneMatch(a -> a == this)) {
            throw new BizException(InventoryError.INV_ALLOCATION_STATE);
        }
    }
}
