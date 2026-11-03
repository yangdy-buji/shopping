package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;

/**
 * 包裹内商品摘要（PackageShipped）：title 为通知邮件补充——通知模块不能调用履约与交易，只能取事件负载（变更 iteration-3 #17）。
 *
 * @param unitCost 出库单位成本（库存 SHIP 流水 stock_log.unit_cost，移动加权，4 位小数）；一期收尾切片 D 追加（变更 iteration-4 #400），
 *     没有成本记录（从未按单价入库）或旧事件为空。结算据此确认自营 COGS
 * @param cost 本行出库成本 = Σ 各仓流水 unit_cost × 数量，按 Money 规则取 2 位；无成本记录的部分不计入，全部无成本为空
 */
public record PackageLineBrief(
        long itemId, long offerId, long productId, String title, Quantity quantity, BigDecimal unitCost, Money cost) {

    /** 迭代 3 的构造器（无成本），保持源码兼容。 */
    public PackageLineBrief(long itemId, long offerId, long productId, String title, Quantity quantity) {
        this(itemId, offerId, productId, title, quantity, null, null);
    }
}
