package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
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
 * {@link PriceContext} 的默认实现：只在一次计价内使用，非线程安全。行保持加入顺序（尾差按行顺序落点，结果可重放）。
 * 交易按购物车 / 结算会话的输入构造：{@code DefaultPriceContext.builder(mode, currency, at).buyerId(..).shipTo(..).lines(..).build()}。
 */
public final class DefaultPriceContext implements PriceContext {

    private final PricingMode mode;
    private final Long buyerId;
    private final ShipToAddress shipTo;
    private final Currency currency;
    private final Instant at;
    private final LinkedHashMap<String, PriceLine> lines = new LinkedHashMap<>();
    private List<SplitGroup> groups = List.of();
    private final LinkedHashMap<String, Money> groupFreights = new LinkedHashMap<>();
    private PromotionQuote promotionQuote;
    private TaxResult taxResult;
    private final List<AmountDetail> details = new ArrayList<>();
    private final List<PriceWarning> warnings = new ArrayList<>();

    private DefaultPriceContext(Builder b) {
        this.mode = Objects.requireNonNull(b.mode, "mode");
        this.currency = Objects.requireNonNull(b.currency, "currency");
        this.at = Objects.requireNonNull(b.at, "at");
        this.buyerId = b.buyerId;
        this.shipTo = b.shipTo;
        b.lines.forEach(this::addLine);
    }

    public static Builder builder(PricingMode mode, Currency currency, Instant at) {
        return new Builder(mode, currency, at);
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
        Objects.requireNonNull(line, "line");
        if (lines.putIfAbsent(line.lineKey(), line) != null) {
            throw new IllegalArgumentException("duplicate lineKey: " + line.lineKey());
        }
    }

    @Override
    public void replaceLine(PriceLine line) {
        Objects.requireNonNull(line, "line");
        if (!lines.containsKey(line.lineKey())) {
            throw new IllegalArgumentException("unknown lineKey: " + line.lineKey());
        }
        lines.put(line.lineKey(), line);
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
        Objects.requireNonNull(groupKey, "groupKey");
        if (freight.isNegative()) {
            throw new IllegalArgumentException("freight must not be negative");
        }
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
        details.add(Objects.requireNonNull(detail, "detail"));
    }

    @Override
    public List<AmountDetail> details() {
        return Collections.unmodifiableList(details);
    }

    @Override
    public void warn(PriceWarning warning) {
        warnings.add(Objects.requireNonNull(warning, "warning"));
    }

    @Override
    public List<PriceWarning> warnings() {
        return Collections.unmodifiableList(warnings);
    }

    @Override
    public PriceResult toResult() {
        return PriceResultAssembler.assemble(this);
    }

    /** 构造器：mode、currency、at 必填；buyerId、shipTo 按模式可空。 */
    public static final class Builder {
        private final PricingMode mode;
        private final Currency currency;
        private final Instant at;
        private Long buyerId;
        private ShipToAddress shipTo;
        private final List<PriceLine> lines = new ArrayList<>();

        private Builder(PricingMode mode, Currency currency, Instant at) {
            this.mode = mode;
            this.currency = currency;
            this.at = at;
        }

        public Builder buyerId(Long buyerId) {
            this.buyerId = buyerId;
            return this;
        }

        public Builder shipTo(ShipToAddress shipTo) {
            this.shipTo = shipTo;
            return this;
        }

        public Builder lines(List<PriceLine> lines) {
            this.lines.addAll(lines);
            return this;
        }

        public DefaultPriceContext build() {
            return new DefaultPriceContext(this);
        }
    }
}
