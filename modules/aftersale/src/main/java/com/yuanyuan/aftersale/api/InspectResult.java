package com.yuanyuan.aftersale.api;

/** 验收分级；OPEN_BOX 一期按残次入库；MISMATCH 非原物或空包，视为拒绝并计入滥用记录。 */
public enum InspectResult {
    RESELLABLE,
    OPEN_BOX,
    DEFECTIVE,
    UNSALEABLE,
    MISMATCH
}
