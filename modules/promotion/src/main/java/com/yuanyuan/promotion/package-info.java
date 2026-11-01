/** 营销。设计分页：10-营销与优惠；专题 13-赠品。 */
@org.springframework.modulith.ApplicationModule(
        id = "promotion",
        displayName = "营销",
        allowedDependencies = {"config :: api", "product :: api", "user :: api"})
package com.yuanyuan.promotion;
