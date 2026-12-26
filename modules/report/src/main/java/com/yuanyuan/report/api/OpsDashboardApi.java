package com.yuanyuan.report.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 管理后台工作台经营指标（管理后台 #1“核心指标：GMV、订单数、支付成功率、退款率”；通知与统计 §7 看板；变更 iteration-4 #387）。
 * 数据来自 report_daily_seller_category（OrderPaid / AftersaleRefunded 累加，金额口径以账本为准，看板为运营参考）与支付单（支付成功率）。只读。
 */
public interface OpsDashboardApi {

    /**
     * @param today 站点业务日；为空取今天
     * @param sellerId 为空不限卖家（一期自营 = 1）
     */
    default DashboardMetrics metrics(LocalDate today, Long sellerId) {
        return metrics(today, sellerId, null);
    }

    /**
     * 按业务身份筛选（平台 SPI A7，platform-spi #64）。
     *
     * @param bizCode 业务身份编码，为空不筛选；选中节点含其子身份（如 self.vsmall.2c 含 voucher.self.vsmall.2c）。
     *     支付成功率按支付单的业务身份筛选，支付单是父单级（各子单身份的公共祖先），混合父单只计入公共祖先及其祖先节点。
     *     本版本上线前的汇总没有业务身份，只在不筛选时计入
     */
    default DashboardMetrics metrics(LocalDate today, Long sellerId, String bizCode) {
        return metrics(today, sellerId, bizCode, false);
    }

    /** @param includeTest 是否含测试单（plat.test，变更 iteration-5 #1056）；其余重载都不含 */
    DashboardMetrics metrics(LocalDate today, Long sellerId, String bizCode, boolean includeTest);

    /**
     * @param today 今日
     * @param last7Days 含今日的近 7 个业务日合计
     * @param daily 近 7 个业务日逐日（升序，没有数据的日子补 0）
     * @param topCategories 近 7 日按 GMV 的类目下钻（最多 10 个；categoryId = 0 为未知类目）
     */
    record DashboardMetrics(
            LocalDate businessDay,
            Period today,
            Period last7Days,
            List<DayPoint> daily,
            List<CategoryPoint> topCategories) {}

    /**
     * @param paySuccessRate 期间内创建的买家支付单中已支付的比例（0–1，4 位小数）；没有支付单为空
     * @param refundRate 退款金额 / 实付（0–1，4 位小数）；实付为 0 时为空
     */
    record Period(
            Money gmv,
            Money paidAmount,
            int paidOrders,
            BigDecimal paidUnits,
            int buyers,
            Money refundAmount,
            BigDecimal paySuccessRate,
            BigDecimal refundRate) {}

    record DayPoint(LocalDate businessDay, Money gmv, int paidOrders, Money refundAmount) {}

    /** @param categoryName 未知类目（categoryId = 0 或已删除）为空 */
    record CategoryPoint(long categoryId, String categoryName, Money gmv, int paidOrders, Money refundAmount) {}
}
