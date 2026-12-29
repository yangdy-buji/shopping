package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 售后单列表行（买家、管理后台队列与客服侧栏聚合共用）。
 *
 * @param policyIn 政策内（自动批准）
 * @param riskFlag DEST_MISMATCH / TRACKING_REUSED，正常为空
 * @param actions 买家可执行动作（与详情同一个 AftersaleActionPolicy）；后台视图为空
 * @param firstItemImage 首个商品行下单时的商品图
 * @param sellerId 所属商家（变更 iteration-5 #1067）；旧签名为 0
 */
public record AftersaleSummaryView(
        String aftersaleNo,
        String orderNo,
        AftersaleType type,
        AftersaleStatus status,
        Initiator initiator,
        String reasonCode,
        Money applyAmount,
        Money refundTotal,
        AftersaleRefundStatus refundStatus,
        String firstItemTitle,
        Instant createdAt,
        Instant nodeDeadlineAt,
        boolean policyIn,
        String riskFlag,
        List<String> actions,
        String firstItemImage,
        long sellerId) {

    public AftersaleSummaryView {
        actions = actions == null ? List.of() : List.copyOf(actions);
    }

    /** 旧签名：没有买家可执行动作与首图（小程序审计 S2，cn-#58 追加）。 */
    public AftersaleSummaryView(
            String aftersaleNo,
            String orderNo,
            AftersaleType type,
            AftersaleStatus status,
            Initiator initiator,
            String reasonCode,
            Money applyAmount,
            Money refundTotal,
            AftersaleRefundStatus refundStatus,
            String firstItemTitle,
            Instant createdAt,
            Instant nodeDeadlineAt,
            boolean policyIn,
            String riskFlag) {
        this(
                aftersaleNo,
                orderNo,
                type,
                status,
                initiator,
                reasonCode,
                applyAmount,
                refundTotal,
                refundStatus,
                firstItemTitle,
                createdAt,
                nodeDeadlineAt,
                policyIn,
                riskFlag,
                List.of(),
                null,
                0);
    }
}
