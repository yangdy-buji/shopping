package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceResultAssembler;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.TaxResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 交易的计价上下文（pricing-core {@link PriceContext} 的实现）：除通用事实外携带交易输入（{@link TradePricingInput}：收货地址快照、
 * offer 快照、按分组选择的配送方式、优惠码、可复用的税务结果等），交易实现的步骤经 {@link #trade(PriceContext)} 读取。
 *
 * <p>{@link #toResult()} 按明细汇总（shop-pricing-core PriceResultAssembler）；明细只由本库的落账步骤写入，交易步骤不写金额组件。
 * shop-pricing-core 的 DefaultPriceContext 没有交易输入的位置，交易自带上下文实现（变更 #80）。
 *
 * <p>生命周期：每次计价 new 一个（PricingService.price），按步骤顺序被读写，结束后连同 {@link TradePricingFacts} 一起交给调用方
 * （结算页组装、计价快照、落单）。非线程安全，不跨请求复用。行按加入顺序保存（LinkedHashMap），顺序影响分组顺序与尾差落点。
 */
public final class TradePriceContext implements PriceContext {

    private final PricingMode mode;
    private final Long buyerId;
    private final ShipToAddress shipTo;
    private final Currency currency;
    private final Instant at;
    private final TradePricingInput input;
    private final TradePricingFacts facts = new TradePricingFacts();
    private final LinkedHashMap<String, PriceLine> lines = new LinkedHashMap<>();
    private List<SplitGroup> groups = List.of();
    private final LinkedHashMap<String, Money> groupFreights = new LinkedHashMap<>();
    private PromotionQuote promotionQuote;
    private TaxResult taxResult;
    private final List<AmountDetail> details = new ArrayList<>();
    private final List<PriceWarning> warnings = new ArrayList<>();

    public TradePriceContext(
            PricingMode mode,
            Long buyerId,
            ShipToAddress shipTo,
            Currency currency,
            Instant at,
            List<PriceLine> initialLines,
            TradePricingInput input) {
        this.mode = mode;
        this.buyerId = buyerId;
        this.shipTo = shipTo;
        this.currency = currency;
        this.at = at;
        this.input = input == null ? TradePricingInput.empty() : input;
        initialLines.forEach(l -> lines.put(l.lineKey(), l));
    }

    /** 交易步骤取交易输入；上下文不是交易实现时抛 IllegalStateException（程序缺陷）。 */
    public static TradePriceContext trade(PriceContext ctx) {
        if (ctx instanceof TradePriceContext t) {
            return t;
        }
        throw new IllegalStateException("trade price steps require TradePriceContext");
    }

    public TradePricingInput input() {
        return input;
    }

    public TradePricingFacts facts() {
        return facts;
    }

    @Override
    public PricingMode mode() {
        return mode;
    }

    @Override
    public Long buyerId() {
        return buyerId;
    }

    @Override
    public ShipToAddress shipTo() {
        return shipTo;
    }

    @Override
    public Currency currency() {
        return currency;
    }

    @Override
    public Instant at() {
        return at;
    }

    @Override
    public List<PriceLine> lines() {
        return List.copyOf(lines.values());
    }

    @Override
    public Optional<PriceLine> line(String lineKey) {
        return Optional.ofNullable(lines.get(lineKey));
    }

    @Override
    public void addLine(PriceLine line) {
        lines.put(line.lineKey(), line);
    }

    @Override
    public void replaceLine(PriceLine line) {
        if (!lines.containsKey(line.lineKey())) {
            throw new IllegalArgumentException("unknown line " + line.lineKey());
        }
        lines.put(line.lineKey(), line);
    }

    /** 移除行（如赠品送完、不可售行在购物车模式下不参与小计）。当前生产代码未使用（赠品送完在落单时按 droppedGiftKeys 跳过）。 */
    public void removeLine(String lineKey) {
        lines.remove(lineKey);
    }

    @Override
    public List<SplitGroup> groups() {
        return groups;
    }

    @Override
    public void setGroups(List<SplitGroup> groups) {
        this.groups = List.copyOf(groups);
    }

    @Override
    public void setGroupFreight(String groupKey, Money freight) {
        groupFreights.put(groupKey, freight);
    }

    @Override
    public Map<String, Money> groupFreights() {
        return Collections.unmodifiableMap(groupFreights);
    }

    @Override
    public void setPromotionQuote(PromotionQuote quote) {
        this.promotionQuote = quote;
    }

    @Override
    public Optional<PromotionQuote> promotionQuote() {
        return Optional.ofNullable(promotionQuote);
    }

    @Override
    public void setTaxResult(TaxResult tax) {
        this.taxResult = tax;
    }

    @Override
    public Optional<TaxResult> taxResult() {
        return Optional.ofNullable(taxResult);
    }

    @Override
    public void addDetail(AmountDetail detail) {
        details.add(detail);
    }

    @Override
    public List<AmountDetail> details() {
        return List.copyOf(details);
    }

    /** 同一警告码 + 同一行只保留第一条（多个步骤可能对同一行发同类警告，如两处都判定不可配送）。 */
    @Override
    public void warn(PriceWarning warning) {
        boolean dup = warnings.stream()
                .anyMatch(w -> w.code().equals(warning.code()) && Objects.equals(w.lineKey(), warning.lineKey()));
        if (!dup) {
            warnings.add(warning);
        }
    }

    @Override
    public List<PriceWarning> warnings() {
        return List.copyOf(warnings);
    }

    /** 某行所在分组（未拆单时为空）。 */
    public Optional<SplitGroup> groupOf(String lineKey) {
        return groups.stream().filter(g -> g.lineKeys().contains(lineKey)).findFirst();
    }

    /** 结果按明细汇总，与 shop-pricing-core 的上下文同一实现（PriceResultAssembler）。 */
    @Override
    public PriceResult toResult() {
        return PriceResultAssembler.assemble(this);
    }
}
