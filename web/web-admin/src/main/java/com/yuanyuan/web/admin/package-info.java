/** 管理后台接口 /api/admin/v1。设计分页：16-工程与规范/02-API 与鉴权规范；02-角色与交互/02-管理后台（一期）。 */
@org.springframework.modulith.ApplicationModule(
        id = "web-admin",
        displayName = "管理后台接口 /api/admin/v1",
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
            "supply :: api",
            "selection :: api",
            "agent :: api",
            "growth :: api",
            "b2b :: api",
            "chat :: api",
            "invoice :: api"
        })
package com.yuanyuan.web.admin;
