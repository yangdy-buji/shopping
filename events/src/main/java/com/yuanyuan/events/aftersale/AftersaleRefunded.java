package com.yuanyuan.events.aftersale;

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
 * @param shippedBeforeRefund 退款时该子单是否已发货（仅供参考：结算冲减合同负债还是收入，以结算自身是否已记转收入凭证为准——确认时点切换为签收后，“已发货未签收”的退款仍应冲合同负债）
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
        List<GiftOutcome> gifts)
        implements DomainEvent {}
