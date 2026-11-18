package com.yuanyuan.spi.tax;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 计算端口。无副作用；引擎保存计算供之后提交（Stripe Tax 计算 90 天内可提交）。 */
public interface CalculationPort {

    /**
     * 计算一个分组的税。返回的行税须逐行覆盖请求的行键，否则抛 {@code INVALID_REQUEST}（{@link TaxReasons#INCONSISTENT_RESPONSE}，
     * 不计入熔断）；收货地址无法定位税区抛 {@code BUSINESS_REJECTED}（{@link TaxReasons#ADDRESS_INVALID}）。
     */
    @SpiOperation(breaker = true, timeoutMs = TaxTimeouts.CALCULATE_MS)
    TaxCalculation calculate(CallContext ctx, TaxCalculationRequest request);
}
