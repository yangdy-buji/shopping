package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;

/**
 * 计价行（交易“计价流水线”PriceLine 的纯数据形态）：输入事实由交易从购物车 / 结算会话与商品快照组装，价格由 BASE_PRICE 步骤写入
 * （不可变，步骤以 {@link PriceContext#replaceLine} 替换）。
 *
 * @param lineKey 购物车行键或立即购买临时键；服务行 = 主行键 + ":" + serviceOfferId；赠品行 = "gift:" + promotionId + ":" + offerId
 * @param parentLineKey GIFT、SERVICE 行指向主商品行
 * @param serviceMode 仅 SERVICE：INCLUDED（单价记 0）/ OPTIONAL
 * @param saleMode 一期只有 IN_STOCK 可售
 * @param fulfillmentType PHYSICAL / VOUCHER / CREDENTIAL / ...
 * @param weightLb 产品毛重（磅），运费按重量分摊用；非实物为空
 * @param unitPrice BASE_PRICE 前为空；含在价内的服务为 0
 * @param priceSource LIST / SALE / GIFT 等
 */
public record PriceLine(
        String lineKey,
        long sellerId,
        long productId,
        long offerId,
        Long planId,
        ItemType itemType,
        String parentLineKey,
        String serviceMode,
        String saleMode,
        Long giftPromotionId,
        Quantity quantity,
        FulfillmentType fulfillmentType,
        String taxCode,
        Long freightTemplateId,
        BigDecimal weightLb,
        Money unitPrice,
        Money regularPrice,
        String priceSource,
        long priceVersion) {}
