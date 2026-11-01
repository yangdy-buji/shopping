package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.List;

/**
 * 可退上限与退款拆分（专题“价格与金额一致性”§5、§6.1）。售后与交易共用；迭代 2 只定义签名，随售后（迭代 3）实现。
 */
public final class RefundCalculator {

    private RefundCalculator() {}

    /** 按件上限：申请剩余全部数量时取行可退余额，否则 行实付 × 申请数量 ÷ 行数量 向下取整到分，再被余额兜住。 */
    public static Money maxRefundable(
            Money linePay, Money lineBalance, Quantity apply, Quantity remainingQty, Quantity lineQty) {
        throw new UnsupportedOperationException("迭代 3 实现");
    }

    /**
     * 把一行的同意金额拆回各组件：takeAll（退完该行余额）时各组件取剩余余额；部分退按比例向零取整到分，差额计入 ITEM_PRICE（不足依次计入 TAX）。
     */
    public static List<ComponentAmount> split(List<ComponentBalance> balances, Money approved, boolean takeAll) {
        throw new UnsupportedOperationException("迭代 3 实现");
    }
}
