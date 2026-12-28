package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.fulfillment.api.PickupApi;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 自提单买家自己不能申请售后的两种情况（变更 cn-#148、cn-#149），展示与执行共用：逾期未取已结案的什么都不能申请；
 * 过了截单或最晚取货时间的不能申请未发货退款，否则等于绕过取消限制。店员与客服不受限。
 */
@Component
class PickupLimits {

    private final PickupApi pickups;

    PickupLimits(PickupApi pickups) {
        this.pickups = pickups;
    }

    /** @param unshipped 申请的是还没交货的退款；返回 null 为不受限 */
    NotAllowed block(OrderContext ctx, boolean unshipped) {
        if (!ctx.order().pickup()) {
            return null;
        }
        String no = ctx.order().orderNo();
        PickupApi.OrderPickup po = pickups.orders(List.of(no)).get(no);
        if (po == null) {
            return null;
        }
        if (po.uncollected()) {
            return NotAllowed.PICKUP_UNCOLLECTED;
        }
        if (!unshipped || po.cancelLock() == null) {
            return null;
        }
        return PickupApi.LOCK_OVERDUE.equals(po.cancelLock()) ? NotAllowed.PICKUP_OVERDUE : NotAllowed.PICKUP_CUTOFF;
    }

    void require(OrderContext ctx, boolean unshipped) {
        NotAllowed block = block(ctx, unshipped);
        if (block != null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(
                            AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                            switch (block) {
                                case PICKUP_UNCOLLECTED -> "pickupUncollected";
                                case PICKUP_OVERDUE -> "pickupOverdue";
                                default -> "pickupCutoff";
                            }));
        }
    }
}
