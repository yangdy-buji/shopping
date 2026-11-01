package com.yuanyuan.events.trade;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.Map;

/**
 * 订单行摘要（OrderCreated、OrderPaid、OrderClosed 共用）。设计的 tags 一期未启用，不放；
 * title、image、unitPrice、payAmount 为通知邮件（ORDER_CONFIRMED 含收据）补充——通知模块不能调用交易（调用矩阵），只能取事件负载（变更 #27）。
 *
 * @param itemType GOODS / GIFT / SERVICE
 * @param parentItemId GIFT、SERVICE 行指向主商品行
 * @param extAttrs 下单快照（一期扩展参数未启用，为空）
 */
public record OrderLineBrief(
        String orderNo,
        long itemId,
        String itemType,
        Long parentItemId,
        long offerId,
        long productId,
        String title,
        String image,
        Quantity quantity,
        Money unitPrice,
        Money payAmount,
        Map<String, String> extAttrs) {}
