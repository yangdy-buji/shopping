package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import java.time.Clock;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 毛利输入（平台 SPI 计划 K3-1）：账本的自营 COGS 凭证按包裹号记（PackageShipped，bizType = COGS），所以这里记下子单的包裹号；
 * 子单全部发出（OrderShipped.allShipped）时在归因快照上记发货时间。毛利本身由日汇总任务读账本计算，不在监听器里算（结算记账也是异步的）。
 * 两个写入都是天然幂等（INSERT IGNORE / 只写一次）。
 */
@Component
class ShipmentListener {

    private final AnalyticsReportRepository repo;
    private final Clock clock;

    ShipmentListener(AnalyticsReportRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(PackageShipped e) {
        if (e.orderNo() == null || e.packageNo() == null) {
            return;
        }
        boolean costExpected = e.lines() != null
                && e.lines().stream().map(PackageLineBrief::cost).anyMatch(c -> c != null && c.isPositive());
        var at = e.shippedAt() == null ? e.occurredAt() : e.shippedAt();
        repo.insertPackage(
                e.orderNo(),
                e.packageNo(),
                costExpected,
                TouchpointService.utc(at),
                TouchpointService.utc(clock.instant()));
    }

    @ApplicationModuleListener
    void on(OrderShipped e) {
        if (!e.allShipped() || e.orderNo() == null) {
            return;
        }
        var at = e.shippedAt() == null ? e.occurredAt() : e.shippedAt();
        repo.markShipped(e.orderNo(), TouchpointService.utc(at));
    }
}
