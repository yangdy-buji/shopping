package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 有效价（价格模型 EffectivePrice）。
 *
 * @param strikePrice strikeType 为 NONE 时为空
 * @param saleEndsAt 仅来源为限时价时有值
 */
public record EffectivePrice(
        long offerId,
        long productId,
        Money unitPrice,
        Money regularPrice,
        PriceSource source,
        long priceVersion,
        Money strikePrice,
        StrikeType strikeType,
        Instant saleEndsAt) {}
