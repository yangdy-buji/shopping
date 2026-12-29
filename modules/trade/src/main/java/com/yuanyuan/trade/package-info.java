/** 交易（含计价）。设计分页：06-交易（购物车·计价·订单）；专题 02/03/04/05/09/10。 */
@org.springframework.modulith.ApplicationModule(
        id = "trade",
        displayName = "交易（含计价）",
        allowedDependencies = {
            "config :: api",
            "product :: api",
            "inventory :: api",
            "promotion :: api",
            "fulfillment :: api",
            "merchant :: api",
            "payment :: api",
            "user :: api",
            "notification :: api",
            "channel-tax :: api"
        })
package com.yuanyuan.trade;
