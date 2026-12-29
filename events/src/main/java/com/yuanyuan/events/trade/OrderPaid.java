package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CooperationMode;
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
 * @param bizCode 子单的业务身份编码（trade_order.biz_code，如 self.vsmall.2c；平台 SPI 计划 A3）。A3 之前登记的事件反序列化为空串
 * @param testOrder 测试单（订单标 plat.test，变更 iteration-5 #1056）：经营看板、销量、归因与广告回传排除；资金、账本、税与履约照常处理。旧事件没有该字段，按 false
 * @param cooperationMode 下单时快照的商家合作模式（多商家，变更 iteration-5 #1063），结算据此记账；旧事件没有该字段，按自营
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
        int buyerPaidOrderCount,
        Boolean testOrder,
        String bizCode,
        CooperationMode cooperationMode)
        implements DomainEvent, BizCoded {

    /** 旧格式（A3 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderPaid {
        bizCode = bizCode == null ? "" : bizCode;
        testOrder = Boolean.TRUE.equals(testOrder);
        cooperationMode = CooperationMode.orSelf(cooperationMode);
    }

    /** 自营订单的形状（多商家之前）。 */
    public OrderPaid(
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
            int buyerPaidOrderCount,
            Boolean testOrder,
            String bizCode) {
        this(
                eventId,
                bizNo,
                occurredAt,
                parentOrderNo,
                orderCountInParent,
                userId,
                sellerId,
                fulfillmentType,
                payNo,
                channelChargeId,
                payAmount,
                paidAt,
                details,
                lines,
                itemAmount,
                discountAmount,
                freightAmount,
                taxAmount,
                regulatoryFeeAmount,
                taxEstimated,
                isFirstPaidOrder,
                isFirstPaidOrderOfAccount,
                buyerPaidOrderCount,
                testOrder,
                bizCode,
                CooperationMode.SELF);
    }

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
