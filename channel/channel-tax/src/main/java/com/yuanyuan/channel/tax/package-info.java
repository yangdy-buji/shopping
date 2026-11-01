/** 税务渠道（Stripe Tax）。设计分页：06-交易（计价·计税步骤）；专题 01-系统交互 §1（channel 的 tax 子包）；非功能与安全基线 §4（Stripe Tax 降级）。 */
@org.springframework.modulith.ApplicationModule(
        id = "channel-tax",
        displayName = "税务渠道（Stripe Tax）",
        allowedDependencies = {"config :: api"})
package com.yuanyuan.channel.tax;
