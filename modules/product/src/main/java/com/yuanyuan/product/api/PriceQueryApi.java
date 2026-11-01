package com.yuanyuan.product.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 价格读接口（价格模型“服务接口”PriceQueryApi）。交易、搜索、web-buyer 读取有效价格；商品模块的上架前置条件也走这里。
 * 设计中的包名 product.price.api 在实现中并入 product.api（Modulith 命名接口只覆盖一个包），见迭代 1 设计变更。
 */
public interface PriceQueryApi {

    /** 最多 200 个 offer；按 query.at() 判断限时价窗口。 */
    List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query);

    /** 按产品聚合在售 offer（不含 gift_only）的起价，供搜索索引与列表。 */
    Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds);

    /** 计价时刻是否有有效价格：商品上架前置条件、购物车与结算共用。 */
    Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at);

    record EffectivePriceQuery(
            List<OfferQty> items, Instant at, String buyerGroup, String channel, boolean bypassCache) {}

    record OfferQty(long offerId, Quantity quantity) {}

    /**
     * @param source LIST / SALE（取价来源）
     * @param strikeType WAS_PRICE / MSRP / NONE（划线价类型，见价格模型“划线价规则”）
     */
    record EffectivePriceView(
            long offerId,
            long productId,
            Money unitPrice,
            Money regularPrice,
            String source,
            long priceVersion,
            Money strikePrice,
            String strikeType,
            Instant saleEndsAt,
            Money unitPricePerMeasure) {}

    record ProductPriceSummaryView(
            long productId, Money minPrice, Money maxPrice, Money minStrike, long lowestOfferId, int offerCount) {}
}
