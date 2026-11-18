package com.yuanyuan.inventory.domain;

/** 库存流水业务类型（stock_log.biz_type）。跨仓调拨 TRANSFER 二期。SUPPLIER_SYNC：供应商虚拟仓可售数同步（供应链 S1），biz_no 为同步请求号。 */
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
    REALLOCATE_IN,
    SUPPLIER_SYNC
}
