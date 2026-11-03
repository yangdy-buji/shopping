package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.util.List;

/**
 * 子单支付成功（trade-events，每个子单一条）。订阅：promotion（markUsed）、fulfillment（建履约单，迭代 3）、settlement（清分与记账：付款记合同负债）、
 * notification（ORDER_CONFIRMED 邮件含收据）、user（新客生命周期）、report。bizNo = orderNo。
 *
 * <p>details 为子单冻结的金额明细（同 order_amount_detail，含出资方与券用途），结算据此生成凭证、不反查。
 * lines 与 freight / tax / regulatoryFee 汇总为通知邮件补充；邮件里的支付方式摘要由通知从 PaySucceeded 取，本事件不带卡信息（变更 #27）。
 *
 * @param fulfillmentType PHYSICAL / VOUCHER / CREDENTIAL
 * @param channelChargeId 渠道扣款 ID（二期 INSTANT 转账 source_transaction）
 * @param orderCountInParent 同一父单的子单数：通知模块按父单聚合 ORDER_CONFIRMED 邮件时据此判断是否已收齐（变更 #27）
 * @param buyerPaidOrderCount 来自 buyer_trade_stats，同一父单各子单相同
 * @param taxEstimated 税为备用税率估算（事后补算，差额平台承担）
 */
public record OrderPaid(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        int orderCountInParent,
        long userId,
        long sellerId,
        FulfillmentType fulfillmentType,
        String payNo,
        String channelChargeId,
        Money payAmount,
        Instant paidAt,
        List<AmountDetailBrief> details,
        List<OrderLineBrief> lines,
        Money itemAmount,
        Money discountAmount,
        Money freightAmount,
        Money taxAmount,
        Money regulatoryFeeAmount,
        boolean taxEstimated,
        boolean isFirstPaidOrder,
        boolean isFirstPaidOrderOfAccount,
        int buyerPaidOrderCount)
        implements DomainEvent {

    /**
     * 金额明细（带符号，优惠为负）。
     *
     * @param itemId 子单级（FREIGHT、SHIPPING_PROMO、运费税、REGULATORY_FEE）为空
     * @param component AmountComponent 名称
     * @param bearer PLATFORM / SELLER，可空
     * @param purpose 仅 COUPON：MARKETING / COMPENSATION（事件目录要求，设计 record 缺，变更 #27）
     */
    public record AmountDetailBrief(
            Long itemId, String component, String sourceId, String bearer, String purpose, Money amount) {}
}
