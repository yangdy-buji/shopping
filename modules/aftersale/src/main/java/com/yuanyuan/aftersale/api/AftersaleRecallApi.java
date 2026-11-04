package com.yuanyuan.aftersale.api;

import java.time.Instant;
import java.util.List;

/**
 * 召回类售后（设计“交易 / ProductRecallOpened：开放召回类售后资格，免退货，补救方式 REFUND / REPLACE / REPAIR”，变更 iteration-5 #69、#70）。
 * 资格由 OrderRecallRefundRequired 登记：未出库的行系统退款（AUTO_REFUND），已出库的行可领取补救（ELIGIBLE）。
 * 买家端（web-buyer）列出与领取，管理后台（web-admin）召回看板取统计。展示与执行共用 {@link RecallLineView#claimable()} 的同一判定。
 */
public interface AftersaleRecallApi {

    /** 买家的召回行（最近在前，最多 100 条）；recallNo 非空时只看该召回。 */
    List<RecallLineView> listForBuyer(long buyerId, String recallNo);

    /**
     * 领取补救：choice 必须等于召回的补救方式；requestId 幂等。
     * <ul>
     *   <li>REFUND：建“仅退款（已发货）”（initiator = BUYER，system_trigger = PRODUCT_RECALL），免退货、不受窗口限制，自动同意并退款</li>
     *   <li>REPLACE：建“补发”，进待审核（WAIT_SELLER_AUDIT），由运营安排换新件后同意；无货可转退款</li>
     *   <li>REPAIR：转客服工单（来源 RECALL_REPAIR）安排维修，不建售后单</li>
     * </ul>
     *
     * @throws com.yuanyuan.common.BizException AFTERSALE_NOT_FOUND（不是该买家的行）、AFTERSALE_NOT_ELIGIBLE（已领取 / 未出库 / 补救方式不符）
     */
    RecallLineView claim(ClaimRecallCommand cmd);

    /** 召回看板统计。 */
    RecallStatsView stats(String recallNo);

    enum RecallLineStatus {
        ELIGIBLE,
        AUTO_REFUND,
        CLAIMED,
        SKIPPED
    }

    record ClaimRecallCommand(String requestId, long buyerId, String recallNo, long itemId, String choice) {}

    /**
     * @param claimable 现在可以领取（ELIGIBLE）；买家端按它显示按钮
     * @param aftersaleNo 系统退款或领取后建的售后单
     * @param caseNo REPAIR 转的客服工单
     */
    record RecallLineView(
            String recallNo,
            String recallTitle,
            String orderNo,
            long itemId,
            String itemTitle,
            String remedy,
            RecallLineStatus status,
            boolean claimable,
            String claimedRemedy,
            String aftersaleNo,
            AftersaleStatus aftersaleStatus,
            String caseNo,
            Instant createdAt,
            Instant claimedAt) {}

    /**
     * @param lines 登记的订单行
     * @param eligibleLines 已出库、开放召回售后的行（含已领取）
     * @param autoRefundLines 未出库、系统退款拦截的行
     * @param claimedLines 买家已领取补救的行（申请数）
     * @param completedLines 已完成：售后单已退款 / 已补发，或 REPAIR 已转客服（完成数）
     * @param buyers 涉及的买家数
     */
    record RecallStatsView(
            String recallNo,
            long lines,
            long eligibleLines,
            long autoRefundLines,
            long claimedLines,
            long completedLines,
            long buyers) {}
}
