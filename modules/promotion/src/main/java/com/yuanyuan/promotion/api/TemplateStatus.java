package com.yuanyuan.promotion.api;

/** 券模板状态（设计为字符串，取值按运营“上线、暂停”补齐，变更 #27）。 */
public enum TemplateStatus {
    DRAFT,
    ACTIVE,
    PAUSED,
    ENDED
}
