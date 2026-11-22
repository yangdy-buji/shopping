package com.yuanyuan.supply.domain;

import com.yuanyuan.spi.supply.ClaimStatus;
import java.util.Map;

/**
 * 索赔状态推进（平台 SPI S9，供应链页「6. 售后索赔」第 4–5 步；platform-spi #905）。纯函数。
 *
 * <p>平台状态：DRAFT → SUBMITTED → PROCESSING → APPROVED / REJECTED → COMPLETED；CANCELLED 为终态。只能前进：供应商消息乱序时，等级更低的状态
 * 丢弃（REJECTED 之后可因申诉回到 PROCESSING，是唯一允许的“回退”）。
 */
public final class ClaimProgress {

    public static final String DRAFT = "DRAFT";
    public static final String SUBMITTED = "SUBMITTED";
    public static final String PROCESSING = "PROCESSING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELLED = "CANCELLED";

    private static final Map<String, Integer> RANK =
            Map.of(DRAFT, 0, SUBMITTED, 1, PROCESSING, 2, APPROVED, 3, REJECTED, 3, COMPLETED, 4, CANCELLED, 5);

    private ClaimProgress() {}

    public static int rank(String status) {
        return RANK.getOrDefault(status, -1);
    }

    /** 当前状态 {@code from} 能否推进到供应商报告的 {@code to}。 */
    public static boolean canMove(String from, ClaimStatus to) {
        String target = to.name();
        if (from.equals(target) || CANCELLED.equals(from) || COMPLETED.equals(from)) {
            return false;
        }
        if (REJECTED.equals(from) && to == ClaimStatus.PROCESSING) {
            return true; // 申诉后重新处理
        }
        if (APPROVED.equals(from) && to == ClaimStatus.REJECTED) {
            return false;
        }
        return rank(target) > rank(from);
    }

    /** 未终结、需要定期同步的状态。 */
    public static boolean open(String status) {
        return SUBMITTED.equals(status) || PROCESSING.equals(status) || APPROVED.equals(status);
    }

    /**
     * 结算方式（{@code SupplierClaimSettled.settlementType}）：驳回 → REJECTED；补发 → RESHIP；退款 → 有索赔端口的退回余额
     * （REFUND_TO_BALANCE，CJ refundType = 1），线下索赔 → RECEIVABLE。退款金额未定时返回 null（等下一次状态）。
     */
    public static String settlementType(String status, String claimType, boolean offline, boolean amountKnown) {
        if (REJECTED.equals(status)) {
            return "REJECTED";
        }
        if (!APPROVED.equals(status) && !COMPLETED.equals(status)) {
            return null;
        }
        if ("RESHIP".equals(claimType)) {
            return "RESHIP";
        }
        if (!amountKnown) {
            return null;
        }
        return offline ? "RECEIVABLE" : "REFUND_TO_BALANCE";
    }
}
