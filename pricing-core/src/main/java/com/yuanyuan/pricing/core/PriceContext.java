package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 计价上下文：只在一次计价内可变，步骤按 {@link StepOrder} 顺序读写。实现在本库（迭代 2 切片 2），交易按会话输入构造。
 * 与设计的差异：设计的 PriceContext 是交易 domain 中的类并直接持有 ReceiverSnapshot、TagContext、QuoteResult 等模块类型；
 * 本库只用纯数据类型，模块类型由交易的步骤实现映射（变更 #10）。
 */
public interface PriceContext {

    PricingMode mode();

    /** DISPLAY 可空（游客）。 */
    Long buyerId();

    /** DISPLAY / CART 可空或只有 zip。 */
    ShipToAddress shipTo();

    Currency currency();

    /** 计价时刻，有效价按它判断时间窗。 */
    Instant at();

    List<PriceLine> lines();

    Optional<PriceLine> line(String lineKey);

    /** 加入展开的服务行或赠品行。 */
    void addLine(PriceLine line);

    /** 按 lineKey 替换（如 BASE_PRICE 写入价格）。 */
    void replaceLine(PriceLine line);

    List<SplitGroup> groups();

    void setGroups(List<SplitGroup> groups);

    /** 基础运费（已按重量分摊到分组）。 */
    void setGroupFreight(String groupKey, Money freight);

    Map<String, Money> groupFreights();

    void setPromotionQuote(PromotionQuote quote);

    Optional<PromotionQuote> promotionQuote();

    void setTaxResult(TaxResult tax);

    Optional<TaxResult> taxResult();

    void addDetail(AmountDetail detail);

    List<AmountDetail> details();

    void warn(PriceWarning warning);

    List<PriceWarning> warnings();

    PriceResult toResult();
}
