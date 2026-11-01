/** 支付渠道（Stripe、PayPal）。设计分页：08-支付；专题 01-系统交互。 */
@org.springframework.modulith.ApplicationModule(
        id = "channel-payment",
        displayName = "支付渠道（Stripe、PayPal）",
        allowedDependencies = {"config :: api"})
package com.yuanyuan.channel.payment;
