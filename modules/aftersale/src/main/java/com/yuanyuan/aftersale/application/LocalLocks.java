package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.util.Collection;

/** 售后行锁（aftersale_item_lock 主键保证同一订单行同一时间只有一个进行中的售后单）；先 INSERT IGNORE 建行，避免间隙锁死锁。 */
final class LocalLocks {

    private LocalLocks() {}

    static void lock(AftersaleStore store, AftersaleSupport s, String aftersaleNo, Collection<Long> itemIds) {
        for (Long itemId : itemIds) {
            if (store.lines.lockItem(itemId, aftersaleNo, s.nowUtc()) == 0
                    && !aftersaleNo.equals(store.lines.itemLockOwner(itemId))) {
                throw new BizException(
                        AftersaleError.AFTERSALE_ITEM_LOCKED,
                        MessageText.variant(AftersaleError.AFTERSALE_ITEM_LOCKED, "item", itemId));
            }
        }
    }
}
