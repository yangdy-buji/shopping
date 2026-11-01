package com.yuanyuan.pricing.core;

/**
 * SUBMIT 遇阻断类警告时 {@link SummaryStep} 的默认异常；交易构造 SummaryStep 时传入映射函数，改抛 BizException(TRADE_SUBMIT_BLOCKED)。
 */
public class SubmitBlockedException extends RuntimeException {

    private final transient PriceWarning warning;

    public SubmitBlockedException(PriceWarning warning) {
        super("submit blocked: " + warning.code());
        this.warning = warning;
    }

    public PriceWarning warning() {
        return warning;
    }
}
