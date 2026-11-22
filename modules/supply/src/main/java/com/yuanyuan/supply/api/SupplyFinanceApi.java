package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 供应商资金：余额概览与流水对账差异（平台 SPI S9，供应链页「7. 对账」「监控告警」；platform-spi #907、#908）。调用方：web-admin（权限
 * supply:finance，审计由调用方记）。
 */
public interface SupplyFinanceApi {

    List<WalletOverview> walletOverview();

    /** @param status 空 = 未结（PENDING_NEXT_DAY、OPEN） */
    List<ReconDiffView> reconDiffs(String status, String connectionId, int limit);

    /**
     * 运营标记差异已解决或忽略（说明必填）：version 条件更新，冲突 {@link SupplyError#SUP_CONCURRENT_UPDATE}；同时关闭对应 RECON_DIFF 工单。
     *
     * @param outcome RESOLVED / IGNORED
     */
    ReconDiffView resolveDiff(long id, int version, String outcome, String note, long operatorId);

    /**
     * @param daysLeft 可用余额 ÷ 近 7 天日均采购扣款；近 7 天没有扣款为 null
     * @param lowWatermark 水位 = 日均 × supply.wallet.low-days
     */
    record WalletOverview(
            long supplierId,
            String supplierName,
            String connectionId,
            Money available,
            Money frozen,
            Instant observedAt,
            Money avgDailySpend,
            Money lowWatermark,
            BigDecimal daysLeft,
            boolean low,
            Instant lastPaymentAt,
            long openDiffs) {}

    record ReconDiffView(
            long id,
            long supplierId,
            String connectionId,
            LocalDate businessDay,
            String diffType,
            String refType,
            String refId,
            Money expected,
            Money actual,
            String status,
            LocalDate detectedOn,
            String note,
            Long resolvedBy,
            Instant resolvedAt,
            int version) {}
}
