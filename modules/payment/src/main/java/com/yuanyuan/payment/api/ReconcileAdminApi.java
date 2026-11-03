package com.yuanyuan.payment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 渠道日对账（支付“安全与对账”§日对账；PaymentAdminApi 的 runReconcile / listDiffs / resolveDiff / approveDiffResolution，切片 P A18，
 * 变更 iteration-4 #363–#365）。调用方：web-admin（审计由 web-admin 记录）。
 *
 * <p>任务 payment.reconcile 每天 UTC 03:00 对前一 UTC 日执行；后台可手动重跑（幂等键 (provider, day)：明细重拉，未处置的差异重算，已处置的保留）。
 * 差异手工处置与线下退款共用双人复核（复核人 ≠ 发起人）。
 */
public interface ReconcileAdminApi {

    /**
     * 对某渠道某 UTC 日对账（同步执行）。
     *
     * @throws com.yuanyuan.common.BizException PAY_RECONCILE_INVALID（渠道不支持、日期不是过去的日子）、PAY_CHANNEL_UNAVAILABLE（渠道拉取失败）
     */
    ReconcileBatchView runReconcile(String provider, LocalDate day);

    PageResult<ReconcileBatchView> listBatches(String provider, PageQuery page);

    /** @param status PENDING_NEXT_DAY / OPEN / AUTO_FIXED / RESOLVING / RESOLVED / IGNORED，空 = 全部 */
    PageResult<ReconcileDiffView> listDiffs(ReconcileDiffQuery q);

    /**
     * 发起手工处置（OPEN → RESOLVING），等待另一人复核。
     *
     * @param ignore true = 提议忽略（如渠道侧测试数据），false = 提议已处理（已在渠道后台或线下核实并处理）
     * @throws com.yuanyuan.common.BizException PAY_RECONCILE_DIFF_NOT_FOUND / PAY_RECONCILE_DIFF_STATE
     */
    ReconcileDiffView resolveDiff(long diffId, boolean ignore, String resolution, long operatorId);

    /**
     * 复核手工处置：通过 → RESOLVED / IGNORED；驳回 → 回到 OPEN。
     *
     * @throws com.yuanyuan.common.BizException PAY_REVIEW_REQUIRED（复核人 = 发起人）、PAY_RECONCILE_DIFF_STATE
     */
    ReconcileDiffView approveDiffResolution(long diffId, boolean approved, long reviewerId);

    /** 待办计数：待处理（OPEN）与待复核（RESOLVING）。 */
    DiffCounts counts();

    record ReconcileDiffQuery(String provider, LocalDate day, String status, PageQuery page) {}

    record DiffCounts(long open, long resolving, long pendingNextDay) {}

    /**
     * @param status FETCHING / FETCHED / RECONCILED / FAILED
     * @param diffCount 本批新产生的差异（待次日复核 + 待处理）
     * @param autoCount 自动补单数
     */
    record ReconcileBatchView(
            String provider,
            LocalDate day,
            String status,
            int lineCount,
            int diffCount,
            int autoCount,
            String failCode,
            Instant fetchedAt,
            Instant reconciledAt) {}

    /**
     * @param diffType CHANNEL_ONLY（渠道有我方无）/ LOCAL_ONLY（我方有渠道无）/ AMOUNT_MISMATCH / FEE_MISMATCH
     * @param flowType 对应的资金流水类型
     * @param proposedStatus 待复核时的提议（RESOLVED / IGNORED）
     */
    record ReconcileDiffView(
            long id,
            String provider,
            LocalDate day,
            String diffType,
            String flowType,
            String channelRef,
            String balanceTxnId,
            String flowNo,
            Money channelAmount,
            Money localAmount,
            String status,
            String note,
            Long ownerId,
            Instant dueAt,
            String proposedStatus,
            String resolution,
            Long resolvedBy,
            Long approvedBy,
            Instant resolvedAt,
            Instant createdAt) {}
}
