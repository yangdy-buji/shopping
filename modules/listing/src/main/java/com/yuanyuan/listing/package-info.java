/** 站内发品助手。设计分页：03-商品/01-Agent 发品与发品协议。 */
@org.springframework.modulith.ApplicationModule(
        id = "listing",
        displayName = "站内发品助手",
        allowedDependencies = {"config :: api", "product :: api", "fulfillment :: api"})
package com.yuanyuan.listing;
