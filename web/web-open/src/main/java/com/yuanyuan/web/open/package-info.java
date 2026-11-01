/** 开放接口 /open/… 与 MCP。设计分页：03-商品/01-Agent 发品与发品协议；API 与鉴权规范 §9。 */
@org.springframework.modulith.ApplicationModule(
        id = "web-open",
        displayName = "开放接口 /open/… 与 MCP",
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
            "report :: api"
        })
package com.yuanyuan.web.open;
