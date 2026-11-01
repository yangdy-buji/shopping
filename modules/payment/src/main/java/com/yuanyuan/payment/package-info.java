/** 支付。设计分页：08-支付。 */
@org.springframework.modulith.ApplicationModule(
        id = "payment",
        displayName = "支付",
        allowedDependencies = {"config :: api", "channel-payment :: api"})
package com.yuanyuan.payment;
