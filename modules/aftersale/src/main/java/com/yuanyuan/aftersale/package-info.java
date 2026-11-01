/** 售后。设计分页：07-售后（逆向交易）。 */
@org.springframework.modulith.ApplicationModule(
        id = "aftersale",
        displayName = "售后",
        allowedDependencies = {
            "config :: api",
            "trade :: api",
            "fulfillment :: api",
            "promotion :: api",
            "inventory :: api",
            "payment :: api",
            "cs :: api",
            "user :: api"
        })
package com.yuanyuan.aftersale;
