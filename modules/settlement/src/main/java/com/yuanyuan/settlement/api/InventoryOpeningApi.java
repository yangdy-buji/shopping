package com.yuanyuan.settlement.api;

import com.yuanyuan.common.Money;

/**
 * 期初库存估值补记（UAT E20，变更 iteration-5 #726，请用户确认）：账本原则上完全事件驱动，这是唯一的同步写接口，只用于一次性补记切片 D2 上线前
 * 没有凭证的在库价值。金额不由操作员填写：调用方（web-admin）先取报表 {@code InventoryValuationApi.openingBackfill()} 按数据算出的金额，
 * 且须与当前账实差额在容差内一致才调用。凭证 INVENTORY / OPENING-VALUATION，固定来源键（uk_source_event）保证全库只记一次；
 * 正数借 INVENTORY_ASSET、贷 OPENING_BALANCE_EQUITY，负数反向；凭证日期为记账当时。须在调用方事务内调用（与审计同一事务）。
 */
public interface InventoryOpeningApi {

    /**
     * @param amount 带符号金额（正 = 库存账面增加），0 返回 NOTHING
     */
    OpeningPostResult postOpeningValuation(Money amount);

    enum Outcome {
        POSTED,
        /** 已记过（固定来源键重复），本次未写 */
        ALREADY_POSTED,
        /** 金额为 0，不出凭证 */
        NOTHING
    }

    /** @param journalNo 本次新写的凭证号；ALREADY_POSTED / NOTHING 时为空 */
    record OpeningPostResult(Outcome outcome, String journalNo) {}
}
