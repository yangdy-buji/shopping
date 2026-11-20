package com.yuanyuan.selection.domain;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * AI 采纳率与命中率的判定口径（纯函数；选品页「上架后复盘」两个放权指标；平台 SPI 计划 X4 步骤 4；设计变更 platform-spi #664）。
 *
 * <ul>
 *   <li><b>上架决策</b>（X3 的决定，AI 当时建议 LIST / WATCH / SKIP）：上架 30 天后销量 ≥ 预期下沿为 MET，否则 MISSED。AI 建议 LIST 且 MET、
 *       建议 WATCH / SKIP 且 MISSED 为命中；人工只有「上架」能看到结果（观察、驳回的商品没有实际数据，不计），MET 为命中。
 *   <li><b>复盘决策</b>（AI 建议 BOOST / KEEP / ADJUST / WATCH / DELIST）：卡片之后 30 天的销量 ≥ 预期下沿为 MET，否则 MISSED；期间已下架为
 *       DELISTED（不评估）。AI 建议 DELIST 且 MISSED、建议其余（保留类）且 MET 为命中；人工没下架的（含不采纳 DELIST）MET 为命中，采纳下架的
 *       不评估。
 *   <li>采纳：上架决策 LIST ↔ LIST、WATCH ↔ WATCH、SKIP ↔ REJECT；复盘卡片 human_action = ADOPTED。
 * </ul>
 */
public final class HitRules {

    public static final String MET = "MET";
    public static final String MISSED = "MISSED";
    public static final String DELISTED = "DELISTED";
    public static final String NO_EXPECTATION = "NO_EXPECTATION";

    private HitRules() {}

    /** 30 天销量对比预期下沿。 */
    public static String outcome(ReviewRules.Expectation e, long units30) {
        if (e == null) {
            return NO_EXPECTATION;
        }
        return BigDecimal.valueOf(units30).compareTo(e.unitsLow()) >= 0 ? MET : MISSED;
    }

    public static boolean evaluable(String outcome) {
        return MET.equals(outcome) || MISSED.equals(outcome);
    }

    /** 上架决策：AI 是否命中；结果不可评估或没有 AI 建议为空。 */
    public static Optional<Boolean> aiListingHit(String aiRecommendation, String outcome) {
        if (aiRecommendation == null || !evaluable(outcome)) {
            return Optional.empty();
        }
        return switch (aiRecommendation) {
            case "LIST" -> Optional.of(MET.equals(outcome));
            case "WATCH", "SKIP" -> Optional.of(MISSED.equals(outcome));
            default -> Optional.empty();
        };
    }

    /** 上架决策是否「采纳 AI 建议」。 */
    public static boolean listingAdopted(String aiRecommendation, String decision) {
        if (aiRecommendation == null || decision == null) {
            return false;
        }
        return switch (aiRecommendation) {
            case "LIST" -> "LIST".equals(decision);
            case "WATCH" -> "WATCH".equals(decision);
            case "SKIP" -> "REJECT".equals(decision);
            default -> false;
        };
    }

    /** 复盘决策：AI 是否命中。 */
    public static Optional<Boolean> aiReviewHit(String aiRecommendation, String outcome) {
        if (aiRecommendation == null || !evaluable(outcome)) {
            return Optional.empty();
        }
        return Optional.of(ReviewRules.DELIST.equals(aiRecommendation) ? MISSED.equals(outcome) : MET.equals(outcome));
    }

    /** 复盘决策：人工（保留了商品）是否命中；采纳下架的不评估。 */
    public static Optional<Boolean> humanReviewHit(String outcome) {
        return evaluable(outcome) ? Optional.of(MET.equals(outcome)) : Optional.empty();
    }
}
