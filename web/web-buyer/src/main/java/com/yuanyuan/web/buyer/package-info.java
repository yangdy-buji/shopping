/** 买家接口 /api/buyer/v1。设计分页：16-工程与规范/02-API 与鉴权规范；02-角色与交互/01-买家端。 */
@org.springframework.modulith.ApplicationModule(
        id = "web-buyer",
        displayName = "买家接口 /api/buyer/v1",
        allowedDependencies = {
            "config :: api",
            "user :: api",
            "merchant :: api",
            "product :: api",
            "inventory :: api",
            "search :: api",
            "listing :: api",
            "trade :: api",
            "promotion :: api",
            "payment :: api",
            "aftersale :: api",
            "fulfillment :: api",
            "cs :: api",
            "settlement :: api",
            "notification :: api",
            "report :: api",
            "analytics :: api",
            "growth :: api",
            "invoice :: api"
        })
package com.yuanyuan.web.buyer;
