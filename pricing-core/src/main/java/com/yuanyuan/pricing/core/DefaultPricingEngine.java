package com.yuanyuan.pricing.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * {@link PricingEngine} 的实现：构造时按 {@link PriceStep#order()} 排序（序号不能重复，保证执行顺序确定），每次计价依次执行对该模式启用的步骤，
 * 返回 {@link PriceContext#toResult()}。无状态、线程安全，交易以 Spring Bean 装配一份即可。
 *
 * <p>交易用 {@link #withLibrarySteps(List, Function)} 构造：传入自己实现的步骤（OFFER_CHECK、LIMIT_CHECK、BASE_PRICE、SPLIT、
 * ORDER_PROMOTION、GIFT、TAX 等），本库补上落账步骤（{@link PostingSteps}）与 {@link SummaryStep}。
 *
 * <p>完整执行顺序与各模式启用情况见 {@link StepOrder}。引擎本身无副作用；步骤里的外部调用（取价、选仓预演、营销试算、运费、税）
 * 都是只读试算，因此 CONFIRM 可反复调用，SUBMIT 用同一份代码全量重算（专题 04 §4.1：CONFIRM 与 SUBMIT 同一流水线，SUBMIT 全部重算）。
 */
public final class DefaultPricingEngine implements PricingEngine {

    private final List<PriceStep> steps;

    public DefaultPricingEngine(List<? extends PriceStep> steps) {
        List<PriceStep> sorted = new ArrayList<>(steps);
        sorted.sort(Comparator.comparingInt(PriceStep::order));
        Set<Integer> seen = new HashSet<>();
        for (PriceStep s : sorted) {
            if (!seen.add(s.order())) {
                throw new IllegalArgumentException("duplicate step order: " + s.order());
            }
        }
        this.steps = List.copyOf(sorted);
    }

    /**
     * @param moduleSteps 交易实现的步骤；序号不能与本库步骤（11 / 31 / 36 / 41 / 51 / 56 / 61 / 90）重复
     * @param blockedError SUBMIT 遇阻断警告时抛出的异常
     */
    public static DefaultPricingEngine withLibrarySteps(
            List<? extends PriceStep> moduleSteps, Function<PriceWarning, ? extends RuntimeException> blockedError) {
        List<PriceStep> all = new ArrayList<>(moduleSteps);
        all.addAll(librarySteps(blockedError));
        return new DefaultPricingEngine(all);
    }

    /** 本库的纯计算步骤：落账（11 / 31 / 36 / 41 / 51 / 56 / 61）与汇总校验（90）。 */
    public static List<PriceStep> librarySteps(Function<PriceWarning, ? extends RuntimeException> blockedError) {
        return List.of(
                new PostingSteps.ItemPricePosting(),
                new PostingSteps.OrderPromotionPosting(),
                new PostingSteps.GiftPosting(),
                new PostingSteps.CouponPosting(),
                new PostingSteps.FreightPosting(),
                new PostingSteps.ShippingPromotionPosting(),
                new PostingSteps.TaxPosting(),
                new SummaryStep(blockedError));
    }

    public List<PriceStep> steps() {
        return steps;
    }

    @Override
    public PriceResult price(PriceContext ctx) {
        for (PriceStep s : steps) {
            if (s.enabledFor(ctx.mode())) {
                s.apply(ctx);
            }
        }
        return ctx.toResult();
    }
}
