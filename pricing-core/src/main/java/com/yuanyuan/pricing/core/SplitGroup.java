package com.yuanyuan.pricing.core;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.util.List;

/**
 * 拆单分组（= 一张子单；交易“拆单”）：同一卖家按发货仓、配送方、履约类型、配送方式拆分。CONFIRM 用库存 previewSourcing 的预分配，
 * SUBMIT 用 sourceAndLock 的实际分配重拆。分组决定发货地（税）与运费。
 *
 * @param groupKey 稳定键（split_key），结算会话按它记配送方式
 * @param warehouseId 发货仓；非实物为空
 * @param shipFromZip 发货地邮编（税务引擎需要）；非实物为空
 * @param deliveryBy PLATFORM（平台配送）/ SELLER（商家配送）
 * @param shippingMethod STANDARD / EXPEDITED，对应运费模板 service_level
 */
public record SplitGroup(
        String groupKey,
        long sellerId,
        FulfillmentType fulfillmentType,
        Long warehouseId,
        String shipFromZip,
        String shipFromState,
        DeliveryBy deliveryBy,
        String shippingMethod,
        List<String> lineKeys) {}
