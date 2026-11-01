package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.List;

/**
 * 最大余数法分摊（专题“价格与金额一致性”§4.4、§6.1）：各行先向下取整到分，剩余的分按小数部分从大到小逐行补 0.01（相同按行顺序）；
 * 结果之和恒等于 total，权重为 0 的行分到 0，total 为负时结果同号。交易、营销、售后共用。迭代 2 切片 2 实现。
 */
public final class Allocator {

    private Allocator() {}

    /**
     * @param weights 与结果一一对应；全为 0 时抛 IllegalArgumentException
     */
    public static List<Money> allocate(Money total, List<BigDecimal> weights) {
        throw new UnsupportedOperationException("迭代 2 切片 2 实现");
    }
}
