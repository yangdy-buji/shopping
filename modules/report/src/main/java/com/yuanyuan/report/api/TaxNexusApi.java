package com.yuanyuan.report.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 经济关联（economic nexus）阈值监控（管理后台 #9，变更 iteration-5 #254）：近 12 个月按收货州累计销售额与子单数，与 sys_config
 * tax.nexus.thresholds 比较。只读、结果不落库。口径与按州销售税报表相同（付款子单，税前、不扣退款；各州实际口径不一，待财务核实）。
 */
public interface TaxNexusApi {

    TaxNexusReport monitor();

    /** @param status OK / NEAR（达到提醒比例）/ EXCEEDED */
    record TaxNexusRow(
            String state,
            Money sales,
            int orders,
            Money salesThreshold,
            Integer ordersThreshold,
            BigDecimal ratio,
            String status,
            boolean registered,
            LocalDate registeredFrom) {}

    /** @param from 统计窗口起（业务日） @param to 统计窗口止（业务日） */
    record TaxNexusReport(LocalDate from, LocalDate to, List<TaxNexusRow> rows) {}
}
