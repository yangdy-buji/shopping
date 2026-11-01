package com.yuanyuan.inventory.domain;

/** 库存流水业务类型（stock_log.biz_type）。跨仓调拨 TRANSFER 二期。 */
public enum StockBizType {
    INIT,
    ADJUST,
    STOCKTAKE,
    LOCK,
    UNLOCK,
    DEDUCT,
    SHIP,
    RESTORE,
    RESTORE_DEFECTIVE,
    SCRAP,
    RTV,
    LIQUIDATE,
    HAZMAT_DISPOSAL,
    RESHIP_DEDUCT,
    REALLOCATE_OUT,
    REALLOCATE_IN
}
