package com.yuanyuan.promotion.api;

/** 优惠码种类：ONE_TIME 一次性码（批量生成，至少 10 位）、PUBLIC 通用码（设计为字符串，变更 #27）。 */
public enum CodeKind {
    ONE_TIME,
    PUBLIC
}
