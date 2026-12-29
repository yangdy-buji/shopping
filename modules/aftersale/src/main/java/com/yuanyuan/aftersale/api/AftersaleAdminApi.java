package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 管理后台：客服与平台运营（售后“服务接口（Java）”AftersaleAdminApi；调用方 web-admin，写操作与 AuditApi 同一事务）。
 *
 * <p>一期不设独立的平台介入：listInterventions / arbitrate 为二期；客服主管对升级工单的判定以 createOnBehalf(force = true) 强制退款实现
 * （超过阈值的双人复核见 {@link #requestForceRefund} / {@link #reviewForceRefund}，迭代 4 #123），裁决附带赔付由客服域直接建赔付单（变更 iteration-3 #25）。
 * 退款滥用名单的查询与维护归用户模块风控（user.api RiskApi.refundRisk / RiskAdminApi，表 refund_risk），售后不另建（变更 #18）。
 */
public interface AftersaleAdminApi {

    /**
     * 平台视角的售后队列与列表（变更 iteration-5 #1067）：含第三方商家的售后单，每行带 sellerId。
     *
     * @param sellerId 只看某个商家；null = 全部商家
     */
    PageResult<AftersaleSummaryView> list(Long sellerId, AftersaleListQuery query);

    /**
     * 客服代客发起或平台强制退款：initiator = PLATFORM，force = true 时跳过审核直接进入退款（未发货行仍先拦截）。
     * force = true 且该订单强制退款累计（含本次）超过复核阈值时拒绝（AFTERSALE_REVIEW_REQUIRED），须改用 {@link #requestForceRefund}。
     */
    AftersaleView createOnBehalf(PlatformAftersaleCommand cmd);

    /**
     * 发起强制退款（迭代 4 #123；售后“退款”、专题 10 §4“运营强制退款超过 $500 需双人复核”）：金额由服务端按申请行估算（与按件上限同口径，
     * 不采信请求）；同一订单已执行与待复核的强制退款累计（含本次）超过 sys_config {@code aftersale.force-refund-review-threshold}（默认 500.00）
     * 时只登记待复核，否则直接执行（同 createOnBehalf(force = true)）。两种情况都留一条复核记录（自动通过为 AUTO_APPROVED）。
     * 幂等键 = 发起人 + requestId。
     */
    ForceRefundResult requestForceRefund(PlatformAftersaleCommand cmd);

    /**
     * 门店自提退差价（变更 cn-#144，设计 24 页 §5.4）：按固定规格卖的果蔬实际偏轻，店员把少的部分退给买家。只用于已交货的自提订单，
     * 不退货、不回库存；同一订单累计不超过 {@code fulfillment.pickup.refund-max-amount}，也不超过该行可退余额。
     * 幂等键 = 发起人 + requestId。
     */
    AftersaleView refundPickupDifference(PickupDifferenceCommand cmd);

    record PickupDifferenceCommand(
            String requestId, long sellerId, long operatorId, String orderNo, long itemId, Money amount) {}

    /** 复核：复核人 ≠ 发起人（AFTERSALE_SELF_REVIEW）；通过则以发起人的申请执行强制退款，驳回只记结论。条件更新防并发重复复核。 */
    ForceRefundResult reviewForceRefund(ForceRefundReviewCommand cmd);

    /** 强制退款复核记录（status 为空 = PENDING），按发起时间倒序，最多 200 条。 */
    List<ForceRefundReviewView> listForceRefundReviews(String status);

    /** 退款失败后人工重试：转调支付（新建渠道尝试）；线下退款登记在支付页。 */
    AftersaleView retryRefund(String aftersaleNo, long operatorId);

    /** 售后超时配置（按类型、节点维护时长与动作 AUTO_APPROVE / AUTO_CLOSE / AUTO_INSPECT / TRANSFER_TO_CS）。 */
    void updateTimeoutConfig(TimeoutConfigCommand cmd);

    List<TimeoutConfigView> listTimeoutConfigs();

    /** 按单号重放超时处理（系统设置“定时任务大盘”，记审计）。 */
    AftersaleView replayTimeout(String aftersaleNo, long operatorId);

    record PlatformAftersaleCommand(
            String requestId,
            long operatorId,
            String orderNo,
            AftersaleType type,
            List<ItemApply> items,
            String reasonCode,
            String description,
            String caseNo,
            boolean force) {}

    record ForceRefundReviewCommand(String reviewNo, long reviewerId, boolean approved, String remark) {}

    /**
     * 强制退款复核记录。
     *
     * @param status PENDING / APPROVED / REJECTED / AUTO_APPROVED
     * @param amount 服务端估算的本次退款金额
     * @param orderForcedTotal 发起时该订单已执行与待复核的强制退款累计（不含本次）
     * @param aftersaleNo 执行后生成的售后单号
     */
    record ForceRefundReviewView(
            String reviewNo,
            String orderNo,
            AftersaleType type,
            List<ItemApply> items,
            String reasonCode,
            String description,
            String caseNo,
            Money amount,
            Money orderForcedTotal,
            Money threshold,
            String status,
            long requestedBy,
            Instant requestedAt,
            Long reviewedBy,
            Instant reviewedAt,
            String reviewRemark,
            String aftersaleNo) {}

    /** @param aftersale 已执行时的售后单；待复核或驳回时为空 */
    record ForceRefundResult(ForceRefundReviewView review, AftersaleView aftersale) {}

    /** @param type 为空表示所有类型 */
    record TimeoutConfigCommand(
            long operatorId, AftersaleType type, AftersaleStatus node, int timeoutMinutes, String timeoutAction) {}

    record TimeoutConfigView(AftersaleType type, AftersaleStatus node, int timeoutMinutes, String timeoutAction) {}
}
