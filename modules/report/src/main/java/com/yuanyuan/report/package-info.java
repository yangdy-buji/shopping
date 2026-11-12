/**
 * 统计报表。设计分页：12-通知与统计。fulfillment :: api 只引用发货单状态的“未出库”集合（库存对账口径，变更 iteration-5 #722），不调用履约接口。
 */
@org.springframework.modulith.ApplicationModule(
        id = "report",
        displayName = "统计报表",
        allowedDependencies = {
            "config :: api",
            "user :: api",
            "merchant :: api",
            "channel-messaging :: api",
            "fulfillment :: api"
        })
package com.yuanyuan.report;
