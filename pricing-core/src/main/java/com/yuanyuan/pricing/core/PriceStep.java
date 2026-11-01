package com.yuanyuan.pricing.core;

/**
 * 计价步骤。需要调用其他模块的步骤（取价、选仓预演、营销 quote、运费、税）由交易模块实现并注册为 Spring Bean；
 * 纯计算步骤（落账、分摊、汇总校验）在本库实现。确认订单与提交订单调用同一条流水线。
 */
public interface PriceStep {

    /** 见 {@link StepOrder}。 */
    int order();

    void apply(PriceContext ctx);

    default boolean enabledFor(PricingMode mode) {
        return true;
    }
}
