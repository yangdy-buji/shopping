/** 客服。设计分页：13-客服（咨询、投诉与纠纷）。 */
@org.springframework.modulith.ApplicationModule(
        id = "cs",
        displayName = "客服",
        allowedDependencies = {
            "config :: api",
            "trade :: api",
            "fulfillment :: api",
            "user :: api",
            "product :: api",
            "promotion :: api",
            "channel-open :: api",
            "notification :: api"
        })
package com.yuanyuan.cs;
