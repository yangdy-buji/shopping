/** 商家后台接口 /api/seller/v1。设计分页：02-角色与交互/03-商家端（二期）；变更 iteration-5 #1065、#1066。 */
@org.springframework.modulith.ApplicationModule(
        id = "web-seller",
        displayName = "商家后台接口 /api/seller/v1",
        allowedDependencies = {
            "config :: api",
            "merchant :: api",
            "user :: api",
            "notification :: api",
            "product :: api",
            "inventory :: api",
            "fulfillment :: api",
            "trade :: api",
            "aftersale :: api",
            "settlement :: api",
            "payment :: api",
            "invoice :: api"
        })
package com.yuanyuan.web.seller;
