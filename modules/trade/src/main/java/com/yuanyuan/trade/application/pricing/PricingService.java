package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingEngine;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 计价入口：按交易输入构造 {@link TradePriceContext}（收敛在这里，合并时如改用 shop-pricing-core 的上下文实现只改此处）并调用 {@link PricingEngine}。
 * 引擎与纯计算步骤（落账、分摊、汇总）由 shop-pricing-core 提供（变更 #10）；交易实现调用其他模块的步骤（本包）。
 *
 * <p>全部计价入口（详情页 DISPLAY、购物车 CART、结算 CONFIRM、下单 SUBMIT）都经过这里（改地址 AddressChangePlanner 不走流水线，直接重算运费与税），“确认订单和提交订单调用同一份代码”
 * （06-交易“计价流水线”）。计价本身无副作用（不锁库存、不锁券、不写库），可在事务外重复调用；
 * 计价时刻 {@code at} 决定限时价窗口与营销活动时效（4 参版本取当前时钟）。币种一期固定 USD。
 */
@Service
public class PricingService {

    private final PricingEngine engine;
    private final Clock clock;

    PricingService(PricingEngine engine, Clock clock) {
        this.engine = engine;
        this.clock = clock;
    }

    /** 一次计价的上下文与结果。 */
    public record Priced(TradePriceContext context, PriceResult result) {}

    public Priced price(PricingMode mode, Long buyerId, List<PriceLine> lines, TradePricingInput input) {
        return price(mode, buyerId, lines, input, clock.instant());
    }

    public Priced price(PricingMode mode, Long buyerId, List<PriceLine> lines, TradePricingInput input, Instant at) {
        ReceiverSnapshot r = input == null ? null : input.receiver();
        ShipToAddress shipTo = r == null
                ? null
                : new ShipToAddress(r.line1(), r.line2(), r.city(), r.state(), r.zip(), r.country(), r.regionCode());
        TradePriceContext ctx = new TradePriceContext(mode, buyerId, shipTo, SiteContext.currency(), at, lines, input);
        PriceResult result = engine.price(ctx);
        return new Priced(ctx, result);
    }

    /** 初始计价行：只有行键、offer 与数量；卖家、产品、履约类型等由 OFFER_CHECK 按快照补全，单价由 BASE_PRICE 写入。 */
    public static PriceLine line(String lineKey, long offerId, Long planId, Quantity quantity) {
        return new PriceLine(
                lineKey,
                0L,
                0L,
                offerId,
                planId,
                ItemType.GOODS,
                null,
                null,
                null,
                null,
                quantity,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0L);
    }

    /** 某行按组件的明细合计（优惠为负）；用于购物车 / 结算页按行展示满减、券等。 */
    public static Money lineComponent(PriceResult r, String lineKey, AmountComponent c) {
        Money total = Money.zero(SiteContext.currency());
        for (AmountDetail d : r.details()) {
            if (d.component() == c && lineKey.equals(d.lineKey())) {
                total = total.plus(d.amount());
            }
        }
        return total;
    }
}
