package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Objects;

/**
 * 冲回请求。整笔冲回（{@code full}）不带行与运费，引擎冲回原交易全部金额（含州规定费用）；部分冲回按行与运费冲回。
 *
 * @param transactionId 原交易 id
 * @param reference 冲回单号（退款单号、拒付号或改地址的变更号）
 * @param idempotencyKey 平台生成的幂等键
 * @param full 是否整笔冲回
 * @param lines 部分冲回的行（整笔时为空）
 * @param shippingAmount 部分冲回的运费应税金额，可为 {@code null}
 * @param shippingTax 部分冲回的运费税额，可为 {@code null}
 */
public record TaxReversalRequest(
        String transactionId,
        String reference,
        String idempotencyKey,
        boolean full,
        List<TaxReversalLine> lines,
        Money shippingAmount,
        Money shippingTax) {

    public TaxReversalRequest {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(reference, "reference");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        lines = lines == null ? List.of() : List.copyOf(lines);
    }
}
