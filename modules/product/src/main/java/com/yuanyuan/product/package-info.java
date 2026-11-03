/** 商品（含评价、发品协议）。设计分页：03-商品（产品库与商家商品）/*；14-评价。 */
@org.springframework.modulith.ApplicationModule(
        id = "product",
        displayName = "商品（含评价、发品协议）",
        allowedDependencies = {"config :: api", "inventory :: api", "fulfillment :: api", "user :: api"})
package com.yuanyuan.product;
