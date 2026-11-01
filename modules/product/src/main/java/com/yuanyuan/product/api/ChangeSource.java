package com.yuanyuan.product.api;

/** 改价入口（价格模型 ChangeSource）：所有入口经过同一套护栏。 */
public enum ChangeSource {
    FORM,
    AGENT,
    BATCH,
    SCHEDULE
}
