package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Objects;

/**
 * 已提交的税务交易。
 *
 * @param transactionId 引擎的交易 id
 * @param lines 全部交易行
 * @param shippingAmount 运费应税金额
 * @param shippingTax 运费税额
 */
public record TaxTransaction(
        String transactionId, List<TaxTransactionLine> lines, Money shippingAmount, Money shippingTax) {

    public TaxTransaction {
        Objects.requireNonNull(transactionId, "transactionId");
        lines = lines == null ? List.of() : List.copyOf(lines);
        shippingAmount = shippingAmount == null ? Money.zero() : shippingAmount;
        shippingTax = shippingTax == null ? Money.zero() : shippingTax;
    }
}
