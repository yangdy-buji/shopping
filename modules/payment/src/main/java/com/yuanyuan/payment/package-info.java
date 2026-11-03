/**
 * 支付。设计分页：08-支付。
 *
 * <p>依赖 user :: api（一期收尾切片 F，变更 iteration-4 #398）：隐私处理器回执（PrivacyTaskApi.reportTask）与删除前的法律保留检查
 * （LegalHoldApi），与客服模块同一机制；user 不依赖 payment（含间接），不形成环。
 */
@org.springframework.modulith.ApplicationModule(
        id = "payment",
        displayName = "支付",
        allowedDependencies = {"config :: api", "channel-payment :: api", "user :: api"})
package com.yuanyuan.payment;
