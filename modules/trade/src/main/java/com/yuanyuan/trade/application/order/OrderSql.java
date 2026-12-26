package com.yuanyuan.trade.application.order;

/** 订单查询共用的 SQL 片段（本模块的表）。 */
final class OrderSql {

    /** 排除测试单；tags 是生效订单标的物化，与订单行同库同事务。列名不带表别名时用。 */
    static final String NOT_TEST = "(tags IS NULL OR NOT JSON_CONTAINS_PATH(tags, 'one', '$.\"plat.test\"'))";

    private OrderSql() {}
}
