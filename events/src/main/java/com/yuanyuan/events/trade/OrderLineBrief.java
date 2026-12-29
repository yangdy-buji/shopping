package com.yuanyuan.events.trade;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.Map;

/**
 * 订单行摘要（OrderCreated、OrderPaid、OrderClosed、OrderCompleted 共用）。title、image、unitPrice、payAmount 为通知邮件（ORDER_CONFIRMED 含收据）补充——
 * 通知模块不能调用交易（调用矩阵），只能取事件负载（变更 #27）。
 *
 * @param itemType GOODS / GIFT / SERVICE
 * @param parentItemId GIFT、SERVICE 行指向主商品行
 * @param extAttrs 下单快照（买家选择 + 传到订单行的属性）
 * @param tags 下单标签快照（专题“模型扩展与打标”§9.4，变更 iteration-5 #503）。部署前落库未投递完的事件没有这个字段，消费方用 {@link #tagsOrEmpty()}
 * @param itemAmount 单价 × 数量（优惠与税前），邮件商品行展示用（变更 iteration-5 #698）。部署前落库的事件没有，消费方用 {@link #itemAmountOrPay()}
 * @param categoryId 下单时的后台类目（结算按类目取扣点，变更 iteration-5 #1063）；旧事件与旧订单为空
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
        Map<String, String> extAttrs,
        Map<String, String> tags,
        Money itemAmount,
        Long categoryId) {

    public OrderLineBrief(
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
            Map<String, String> extAttrs,
            Map<String, String> tags) {
        this(
                orderNo,
                itemId,
                itemType,
                parentItemId,
                offerId,
                productId,
                title,
                image,
                quantity,
                unitPrice,
                payAmount,
                extAttrs,
                tags,
                null,
                null);
    }

    public OrderLineBrief(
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
            Map<String, String> extAttrs) {
        this(
                orderNo,
                itemId,
                itemType,
                parentItemId,
                offerId,
                productId,
                title,
                image,
                quantity,
                unitPrice,
                payAmount,
                extAttrs,
                Map.of());
    }

    public Money itemAmountOrPay() {
        return itemAmount == null ? payAmount : itemAmount;
    }

    public Map<String, String> tagsOrEmpty() {
        return tags == null ? Map.of() : tags;
    }
}
