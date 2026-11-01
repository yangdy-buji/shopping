package com.yuanyuan.promotion.api;

/** 参与计算的行类型；赠品行由本模块产出，不作为输入（设计在 promotion.domain，api DTO 引用故放 api）。 */
public enum LineType {
    GOODS,
    SERVICE
}
