package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 退款成功：trade 累加行已退并按 splits / freightSplits 写退款账本、按 TAX 拆分冲回税；promotion onRefund（整父单 GOODS 行全部退完才返还券）；
 * settlement 自营冲减（未转收入冲 DEFERRED_REVENUE、已转收入冲 SELF_REVENUE，以结算自身凭证判定）；search 回扣销量；notification。bizNo = aftersaleNo。
 *
 * @param sellerBorneFreight 卖家承担的运费：追加退运费 + 卖家责任退货面单费
 * @param freightSplits 退运费拆为 FREIGHT / SHIPPING_PROMO / TAX，itemId = 0
 * @param restockingFee 二期预留，一期为 0
 * @param responsibility BUYER / SELLER
 * @param shippedBeforeRefund 是否为发货后的退款：售后类型不是 REFUND_ONLY_UNSHIPPED 即为 true；false = 发货前取消（冷静期 / 申请取消、早期欺诈预警、FTC 超期等系统建的未发货仅退款）。
 *     用户风控据此把发货前取消排除在退款率之外（迭代 4 #122），改变取值口径会影响退款滥用判定。
 *     结算冲减合同负债还是收入不以此为准，以结算自身是否已记转收入凭证为准（确认时点为签收时，“已发货未签收”的退款仍应冲合同负债）
 * @param type AftersaleType 名称（通知区分到仓验收后退款；变更 iteration-5 #320）。发布登记里的旧事件为空
 * @param systemTrigger SYSTEM 发起时的来源（BUYER_CANCEL_IN_COOLING 发 ORDER_CANCELED），否则为空
 * @param refundOnScan 首扫即退（承运商首扫就退款，货还没到仓）
 * @param reasonCode 售后原因码（aftersale_reason.code）；供应链据此判定供应商责任、生成索赔草稿（平台 SPI S6，platform-spi #3xx）。发布登记里的旧事件为空
 * @param testOrder 测试单（订单标 plat.test，变更 iteration-5 #1056）：经营看板、销量、归因与广告回传排除；资金、账本、税与履约照常处理。旧事件没有该字段，按 false
 */
public record AftersaleRefunded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        String parentOrderNo,
        long userId,
        long sellerId,
        String refundNo,
        Money refundTotal,
        Money refundFreight,
        Money sellerBorneFreight,
        List<RefundSplitBrief> freightSplits,
        Money returnLabelFee,
        Money giftDeduction,
        Money restockingFee,
        String responsibility,
        boolean shippedBeforeRefund,
        List<RefundedItem> items,
        List<GiftOutcome> gifts,
        String type,
        String systemTrigger,
        boolean refundOnScan,
        String reasonCode,
        String bizCode,
        Boolean testOrder)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleRefunded {
        bizCode = bizCode == null ? "" : bizCode;
        testOrder = Boolean.TRUE.equals(testOrder);
    }

    /** 追加 testOrder 之前的签名（变更 iteration-5 #1056）。 */
    public AftersaleRefunded(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            String parentOrderNo,
            long userId,
            long sellerId,
            String refundNo,
            Money refundTotal,
            Money refundFreight,
            Money sellerBorneFreight,
            List<RefundSplitBrief> freightSplits,
            Money returnLabelFee,
            Money giftDeduction,
            Money restockingFee,
            String responsibility,
            boolean shippedBeforeRefund,
            List<RefundedItem> items,
            List<GiftOutcome> gifts,
            String type,
            String systemTrigger,
            boolean refundOnScan,
            String reasonCode,
            String bizCode) {
        this(
                eventId,
                bizNo,
                occurredAt,
                aftersaleNo,
                orderNo,
                parentOrderNo,
                userId,
                sellerId,
                refundNo,
                refundTotal,
                refundFreight,
                sellerBorneFreight,
                freightSplits,
                returnLabelFee,
                giftDeduction,
                restockingFee,
                responsibility,
                shippedBeforeRefund,
                items,
                gifts,
                type,
                systemTrigger,
                refundOnScan,
                reasonCode,
                bizCode,
                false);
    }
}
