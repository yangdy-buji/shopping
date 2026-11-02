package com.yuanyuan.report.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 每日对账差异汇总（迭代 4 切片 1，变更 iteration-4 #25）：一个业务日（America/Los_Angeles）的钱货互锁巡检差异、金额一致性差异、
 * 税务补算差异（order_tax_recalc 当日重算且差异非 0）与事件发布登记未完成数，以及“连续零差异天数”。只读。调用方：web-admin（settlement:read）。
 */
public interface ReconciliationApi {

    /** @param businessDay 业务日；为空取前一业务日 */
    ReconciliationView daily(LocalDate businessDay);

    /**
     * @param snapshot true = 计数来自每日汇总任务的快照（report.recon-summary）；false = 当天尚未汇总，按当前数据现算
     * @param zeroDiffStreak 截至最近一次汇总的连续零差异天数（快照逐日连续且四项全为 0）
     * @param streakSince 连续零差异的起始业务日；streak 为 0 时为空
     * @param recent 最近 14 个已汇总业务日（倒序）
     */
    record ReconciliationView(
            LocalDate businessDay,
            boolean snapshot,
            DaySummary summary,
            int zeroDiffStreak,
            LocalDate streakSince,
            List<ConsistencyDiffView> consistencyDiffs,
            List<AmountDiffView> amountDiffs,
            List<TaxRecalcDiffView> taxRecalcDiffs,
            List<DaySummary> recent) {}

    record DaySummary(
            LocalDate businessDay,
            int consistencyDiffs,
            int amountDiffs,
            int taxRecalcDiffs,
            int eventsIncomplete,
            int totalDiffs,
            boolean zeroDiff,
            Instant computedAt) {}

    /** snapshot 为各维度状态快照（JSON 文本，不含个人信息）。 */
    record ConsistencyDiffView(int checkNo, String orderNo, String status, String snapshot, Instant createdAt) {}

    record AmountDiffView(
            String checkCode,
            String parentOrderNo,
            String refNo,
            Money expected,
            Money actual,
            Money difference,
            String status,
            Instant createdAt) {}

    record TaxRecalcDiffView(
            String orderNo, String shipToState, String status, Money estimated, Money recalculated, Money difference) {}
}
