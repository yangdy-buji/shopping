package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 子单详情（买家、管理后台卖家视角与运营视角共用；运营与卖家视角的 receiver 由接口层按权限掩码）。
 *
 * @param statusText 按查看方的阶段文案
 * @param timeline 下单、支付、发货、签收等节点
 * @param packages 包裹（履约迭代 3 起有值，迭代 2 为空）
 * @param paymentMethodBrief 如 "Visa •••• 4242"，取自 PaySucceeded 的品牌与尾号
 * @param actions 由 {@link OrderActionPolicy} 计算
 * @param orderExtAttrs 父单 + 子单参数快照，仅 buyer_visible（一期扩展参数未启用，为空）
 * @param refundedAmount 子单累计已退（trade_order.refunded_amount，退款账本合计，含改地址差额退款；变更 iteration-5 #742）
 * @param cancelRequested 付款后取消已发起、子单仍待发货（取消处理中；与 subText “Cancellation requested” 同一判定）
 * @param returningToSender 承运商正把包裹退回发件人（自动完成暂停原因 RETURN_TO_SENDER 未解除；变更 iteration-5 #746）
 * @param bizCode 子单业务身份编码（trade_order.biz_code，如 self.vsmall.2c；平台 SPI 计划 A3），只展示不参与判定
 */
public record OrderDetailView(
        String orderNo,
        String parentOrderNo,
        long sellerId,
        OrderStatus status,
        String statusText,
        String subText,
        List<TimelineEntry> timeline,
        ReceiverSnapshot receiver,
        List<LineView> lines,
        PriceBreakdownView price,
        List<PackageBrief> packages,
        String paymentMethodBrief,
        Instant payDeadline,
        Instant createdAt,
        Instant paidAt,
        CloseReason closeReason,
        List<ActionView> actions,
        Map<String, String> orderExtAttrs,
        Money refundedAmount,
        boolean cancelRequested,
        boolean returningToSender,
        String bizCode) {

    /** 追加业务身份前的构造器（bizCode 为空串；平台 SPI 计划 A3）。 */
    public OrderDetailView(
            String orderNo,
            String parentOrderNo,
            long sellerId,
            OrderStatus status,
            String statusText,
            String subText,
            List<TimelineEntry> timeline,
            ReceiverSnapshot receiver,
            List<LineView> lines,
            PriceBreakdownView price,
            List<PackageBrief> packages,
            String paymentMethodBrief,
            Instant payDeadline,
            Instant createdAt,
            Instant paidAt,
            CloseReason closeReason,
            List<ActionView> actions,
            Map<String, String> orderExtAttrs,
            Money refundedAmount,
            boolean cancelRequested,
            boolean returningToSender) {
        this(
                orderNo,
                parentOrderNo,
                sellerId,
                status,
                statusText,
                subText,
                timeline,
                receiver,
                lines,
                price,
                packages,
                paymentMethodBrief,
                payDeadline,
                createdAt,
                paidAt,
                closeReason,
                actions,
                orderExtAttrs,
                refundedAmount,
                cancelRequested,
                returningToSender,
                "");
    }

    /** 追加退款与进度事实前的构造器（已退按 0、无进行中的取消与退回）。 */
    public OrderDetailView(
            String orderNo,
            String parentOrderNo,
            long sellerId,
            OrderStatus status,
            String statusText,
            String subText,
            List<TimelineEntry> timeline,
            ReceiverSnapshot receiver,
            List<LineView> lines,
            PriceBreakdownView price,
            List<PackageBrief> packages,
            String paymentMethodBrief,
            Instant payDeadline,
            Instant createdAt,
            Instant paidAt,
            CloseReason closeReason,
            List<ActionView> actions,
            Map<String, String> orderExtAttrs) {
        this(
                orderNo,
                parentOrderNo,
                sellerId,
                status,
                statusText,
                subText,
                timeline,
                receiver,
                lines,
                price,
                packages,
                paymentMethodBrief,
                payDeadline,
                createdAt,
                paidAt,
                closeReason,
                actions,
                orderExtAttrs,
                Money.zero(),
                false,
                false,
                "");
    }

    public record TimelineEntry(String label, Instant at) {}

    public record PackageBrief(String packageNo, String carrier, String trackingNo, String latestEvent) {}
}
