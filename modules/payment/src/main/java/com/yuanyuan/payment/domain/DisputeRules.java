package com.yuanyuan.payment.domain;

import java.util.Set;

/**
 * 渠道拒付状态 → 本地 DisputeStatus（设计 OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED；迭代 4 追加 INQUIRY_CLOSED，变更 iteration-4 #41）。
 * Stripe 状态：warning_needs_response / warning_under_review / warning_closed 为发卡行问询（未扣款），needs_response / under_review /
 * won / lost 为正式拒付；charge_refunded 为问询期间已退款而关闭。Stripe 没有“接受”状态：接受拒付后渠道记 lost，本地按是否复核通过记 ACCEPTED。
 */
public final class DisputeRules {

    private static final Set<String> FINAL = Set.of("WON", "LOST", "ACCEPTED", "INQUIRY_CLOSED");

    private DisputeRules() {}

    /** 发卡行问询：不扣款、不暂停退款、不发 DisputeOpened。 */
    public static boolean isInquiry(String channelStatus) {
        return channelStatus != null
                && (channelStatus.startsWith("warning_") || "charge_refunded".equals(channelStatus));
    }

    /** 新建行的初始状态。 */
    public static String openStatus(String channelStatus) {
        return "under_review".equals(channelStatus) || "warning_under_review".equals(channelStatus)
                ? "UNDER_REVIEW"
                : "OPEN";
    }

    /**
     * @param acceptApproved 本地已复核接受拒付
     * @return 目标状态；未知或缺失的渠道状态返回 null（不改状态）
     */
    public static String target(String channelStatus, boolean acceptApproved) {
        if (channelStatus == null) {
            return null;
        }
        return switch (channelStatus) {
            case "needs_response", "warning_needs_response" -> "OPEN";
            case "under_review", "warning_under_review" -> "UNDER_REVIEW";
            case "won" -> "WON";
            case "lost" -> acceptApproved ? "ACCEPTED" : "LOST";
            case "warning_closed", "charge_refunded" -> "INQUIRY_CLOSED";
            default -> null;
        };
    }

    public static boolean isFinal(String status) {
        return status != null && FINAL.contains(status);
    }

    /** 败诉或接受：累加 dispute_lost_amount，结算记 DISPUTE_LOSS，交易冲回销售税。 */
    public static boolean isLoss(String status) {
        return "LOST".equals(status) || "ACCEPTED".equals(status);
    }
}
