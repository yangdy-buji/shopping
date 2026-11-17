package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.ItemType;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 交易内部接口（交易“服务接口（Java）”TradeInternalApi，设计子包 api.internal 并入 api）：只给售后同步调用（总纲 §3“售后 → 交易”）。状态推进以事件为主，这里只放必须同步的部分。
 *
 * <p>迭代 2 #29 遗留的调用方向（变更 iteration-3 #10）：
 * <ul>
 *   <li>getRefundable 只给售后：支付 → 交易被明确禁止，支付单可退由支付自己按交易流水校验；</li>
 *   <li>getOrderForFulfillment 不放：履约 → 交易会与交易 → 履约形成依赖环（Maven 与 Modulith 都不允许），改为交易在支付成功推进时调用
 *       FulfillmentApi.fulfill 把收件信息与待发商品传给履约。</li>
 * </ul>
 */
public interface TradeInternalApi {

    /**
     * 写入自动完成暂停（auto_complete_hold）：子单为 WAIT_SHIP 或 SHIPPED 时写入并返回 true，已完成 / 已关闭返回 false（照常创建售后，售后期仍按签收起算）。
     * 售后先同步暂停、再建售后单。幂等键 orderNo + reason + bizNo。
     */
    boolean pauseAutoComplete(String orderNo, AutoCompleteHoldReason reason, String bizNo);

    /** 删除对应暂停（只解除该 bizNo），全部解除才恢复计时；幂等。 */
    void resumeAutoComplete(String orderNo, AutoCompleteHoldReason reason, String bizNo);

    /**
     * 售后取订单快照：行实付、已退金额与件数、订单状态、售后政策快照、行级签收时间、配送方。itemIds 为空返回全部行。
     *
     * @throws com.yuanyuan.common.BizException TRADE_ORDER_NOT_FOUND
     */
    OrderForAftersaleView getOrderForAftersale(String orderNo, List<Long> itemIds);

    /** 行与组件级可退余额（原值、已退）与子单运费余额；只读 order_amount_detail 与 order_refund_detail；是 RefundCalculator.maxRefundable 与 split 的输入。 */
    RefundableView getRefundable(String orderNo);

    /** @param refunded 已退（含改地址差额退款） */
    record FreightBalance(Money paid, Money refunded, List<ComponentBalance> components) {
        public Money balance() {
            return paid.minus(refunded);
        }
    }

    /** @param components 行级组件余额（ITEM_PRICE、ORDER_PROMO、COUPON、GIFT_PROMO、TAX …） */
    record LineBalance(
            long itemId,
            ItemType itemType,
            Long parentItemId,
            Quantity quantity,
            Quantity refundedQuantity,
            Money payAmount,
            Money refundedAmount,
            List<ComponentBalance> components) {
        public Money balance() {
            return payAmount.minus(refundedAmount);
        }
    }

    /**
     * @param orderPay 子单实付
     * @param orderRefunded 子单累计已退（退款账本合计）
     * @param freight 子单级组件：FREIGHT、SHIPPING_PROMO、运费税
     */
    record RefundableView(
            String orderNo,
            String parentOrderNo,
            String payNo,
            Money orderPay,
            Money orderRefunded,
            FreightBalance freight,
            List<LineBalance> lines) {}

    /**
     * 售后用的订单行（设计 ItemForAftersale 去掉 tags（一期标签未启用）与 details（组件余额统一取 getRefundable），售后政策用快照 JSON，变更 #21）。
     *
     * @param giftValue GIFT 行原价（未退回时从主商品退款中扣）
     * @param afterSalePolicyJson 下单时的售后政策快照（退货窗口、可退原因、不可退标记）
     * @param shippedAt / signedAt 行级发货与签收时间（来自 OrderShipped / PackageDelivered），未发生为空
     */
    record ItemForAftersale(
            long itemId,
            ItemType itemType,
            Long parentItemId,
            long offerId,
            long productId,
            String title,
            Long giftPromotionId,
            String giftLineKey,
            Money giftValue,
            Quantity quantity,
            Quantity refundedQuantity,
            Money payAmount,
            Money refundedAmount,
            Money taxAmount,
            String afterSalePolicyJson,
            Instant shippedAt,
            Instant signedAt,
            Map<String, String> extAttrs) {}

    /**
     * @param deliveryBy PLATFORM / SELLER
     * @param promisedDeliveryLatest 承诺送达上限（INR 可申请时机）
     * @param orderExtAttrs 父单 + 子单参数快照（AftersalePolicyExt 可按它判定，如礼物订单）
     * @param shipToZip3 当前收货邮编前 3 位（改地址后为新地址；售后 INR 与签收邮编比对，iteration-4 #339）
     * @param bizCode 子单业务身份（trade_order.biz_code，平台 SPI 计划 A3b，变更 platform-spi #14）；售后单取它，null 归一为空串
     */
    record OrderForAftersaleView(
            String orderNo,
            String parentOrderNo,
            String payNo,
            long userId,
            long sellerId,
            OrderStatus status,
            OrderRefundStatus refundStatus,
            FulfillmentType fulfillmentType,
            DeliveryBy deliveryBy,
            boolean disputeHold,
            Instant paidAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant completedAt,
            Instant promisedDeliveryLatest,
            Money freightAmount,
            Money refundedFreight,
            Map<String, String> orderExtAttrs,
            List<ItemForAftersale> items,
            String shipToZip3,
            String bizCode) {

        public OrderForAftersaleView {
            bizCode = bizCode == null ? "" : bizCode;
        }

        /** 追加 bizCode 前的构造器（业务身份为空串；A7 删除）。 */
        public OrderForAftersaleView(
                String orderNo,
                String parentOrderNo,
                String payNo,
                long userId,
                long sellerId,
                OrderStatus status,
                OrderRefundStatus refundStatus,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                boolean disputeHold,
                Instant paidAt,
                Instant shippedAt,
                Instant deliveredAt,
                Instant completedAt,
                Instant promisedDeliveryLatest,
                Money freightAmount,
                Money refundedFreight,
                Map<String, String> orderExtAttrs,
                List<ItemForAftersale> items,
                String shipToZip3) {
            this(
                    orderNo,
                    parentOrderNo,
                    payNo,
                    userId,
                    sellerId,
                    status,
                    refundStatus,
                    fulfillmentType,
                    deliveryBy,
                    disputeHold,
                    paidAt,
                    shippedAt,
                    deliveredAt,
                    completedAt,
                    promisedDeliveryLatest,
                    freightAmount,
                    refundedFreight,
                    orderExtAttrs,
                    items,
                    shipToZip3,
                    "");
        }

        /** 追加 shipToZip3 前的构造器（收货邮编前 3 位为空）。 */
        public OrderForAftersaleView(
                String orderNo,
                String parentOrderNo,
                String payNo,
                long userId,
                long sellerId,
                OrderStatus status,
                OrderRefundStatus refundStatus,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                boolean disputeHold,
                Instant paidAt,
                Instant shippedAt,
                Instant deliveredAt,
                Instant completedAt,
                Instant promisedDeliveryLatest,
                Money freightAmount,
                Money refundedFreight,
                Map<String, String> orderExtAttrs,
                List<ItemForAftersale> items) {
            this(
                    orderNo,
                    parentOrderNo,
                    payNo,
                    userId,
                    sellerId,
                    status,
                    refundStatus,
                    fulfillmentType,
                    deliveryBy,
                    disputeHold,
                    paidAt,
                    shippedAt,
                    deliveredAt,
                    completedAt,
                    promisedDeliveryLatest,
                    freightAmount,
                    refundedFreight,
                    orderExtAttrs,
                    items,
                    null,
                    "");
        }
    }
}
