/** 商品（含评价、发品协议）。设计分页：03-商品（产品库与商家商品）/*；14-评价。 */
@org.springframework.modulith.ApplicationModule(
        id = "product",
        displayName = "商品（含评价、发品协议）",
        // supply :: api：供应商下架 / 成本暂停联动 offer，成本暂停开运营工单（平台 SPI S10；supply 不依赖 product，不成环）
        allowedDependencies = {"config :: api", "inventory :: api", "fulfillment :: api", "user :: api", "supply :: api"
        })
package com.yuanyuan.product;
