package com.yuanyuan.pricing.core;

import java.util.Objects;
import java.util.function.Function;

/**
 * 90：汇总与校验（{@link PriceValidator}）；SUBMIT 遇阻断类警告抛 {@code blockedError} 返回的异常
 * （交易传入 {@code w -> new BizException(TradeError.TRADE_SUBMIT_BLOCKED, ...)}；本库不依赖交易的错误码）。
 */
public final class SummaryStep implements PriceStep {

    private final Function<PriceWarning, ? extends RuntimeException> blockedError;

    public SummaryStep() {
        this(SubmitBlockedException::new);
    }

    public SummaryStep(Function<PriceWarning, ? extends RuntimeException> blockedError) {
        this.blockedError = Objects.requireNonNull(blockedError, "blockedError");
    }

    @Override
    public int order() {
        return StepOrder.SUMMARY;
    }

    @Override
    public void apply(PriceContext ctx) {
        if (ctx.mode() == PricingMode.SUBMIT) {
            for (PriceWarning w : ctx.warnings()) {
                if (w.blocking()) {
                    throw blockedError.apply(w);
                }
            }
        }
        PriceValidator.validate(ctx);
    }
}
