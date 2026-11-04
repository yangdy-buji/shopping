package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;

/**
 * 申请行：数量为 0 表示非按件的部分退款（协商补偿），amount 不超过行可退余额；amount 为空时取按件上限。
 *
 * <p>虚拟商品（迭代 5 切片 5A）：服务券用 uses 指定退几次（为空 = 该行全部剩余次数），数字凭证用 quantity 指定退几份（为空 = 全部未查看的）；
 * 金额由履约 quoteRefund 计算，忽略 amount。
 */
public record ItemApply(long itemId, Quantity quantity, Money amount, Integer uses) {

    /** 追加 uses 前的构造器。 */
    public ItemApply(long itemId, Quantity quantity, Money amount) {
        this(itemId, quantity, amount, null);
    }
}
