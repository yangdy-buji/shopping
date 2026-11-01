package com.yuanyuan.trade.api;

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
        Map<String, String> orderExtAttrs) {

    public record TimelineEntry(String label, Instant at) {}

    public record PackageBrief(String packageNo, String carrier, String trackingNo, String latestEvent) {}
}
