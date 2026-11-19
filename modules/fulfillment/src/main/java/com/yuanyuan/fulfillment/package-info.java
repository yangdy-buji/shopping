/** 履约。设计分页：11-履约与物流。 */
@org.springframework.modulith.ApplicationModule(
        id = "fulfillment",
        displayName = "履约",
        allowedDependencies = {
            "config :: api",
            "inventory :: api",
            "channel-logistics :: api",
            "merchant :: api",
            "user :: api",
            "supply :: api"
        })
package com.yuanyuan.fulfillment;
