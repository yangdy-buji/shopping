package com.yuanyuan.pricing.core;

/**
 * 计价引擎：按 {@link PriceStep#order()} 排序依次执行启用的步骤，返回 {@link PriceContext#toResult()}。
 * 实现在本库（迭代 2 切片 2，构造时传入全部步骤），交易以 Spring Bean 装配。
 */
public interface PricingEngine {

    PriceResult price(PriceContext ctx);
}
