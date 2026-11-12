package com.yuanyuan.report.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.report.domain.InventoryReconRules;
import com.yuanyuan.report.domain.InventoryReconRules.Diff;
import com.yuanyuan.report.infrastructure.InventoryReconMapper;
import com.yuanyuan.report.infrastructure.readonly.InventoryReconQueries;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 库存每日对账（库存与仓储“对账”：locked 合计 = 待支付订单数量、committed 合计 = 未出库发货单件数、流水累加 = 当前库存；
 * 代码原来没有这个任务，因需跨模块取数放在报表只读例外，与 report.consistency-check 同一机制；变更 iteration-4 #383）。
 * 取数在一个只读一致性快照里完成；结果写 inventory_recon_diff（同一业务日重跑先删未处置的再写）。LEDGER 差异当日确认，
 * LOCKED / COMMITTED 连续两个业务日出现同一键才确认（排除售后拦截后待退款等在途窗口）。确认的差异记 ALERT 日志（只含 offer / 仓 id），
 * 指标 report.inventory.recon.open，工作台待办 INVENTORY_RECON_DIFF。
 * 账实核对 VALUATION（切片 D2，变更 iteration-4 #408）：INVENTORY_ASSET 余额 = Σ 自营在库数量 × 移动加权成本，差额超过舍入容差记差异，
 * 连续两个业务日才确认（结算异步记账的在途）。
 */
@Service
public class InventoryReconService {

    private static final Logger log = LoggerFactory.getLogger(InventoryReconService.class);

    private final InventoryReconQueries queries;
    private final InventoryReconMapper mapper;
    private final IdGenerator ids;
    private final Clock clock;
    private final AtomicLong open = new AtomicLong();

    InventoryReconService(
            InventoryReconQueries queries,
            InventoryReconMapper mapper,
            IdGenerator ids,
            ObjectProvider<MeterRegistry> meters,
            Clock clock) {
        this.queries = queries;
        this.mapper = mapper;
        this.ids = ids;
        this.clock = clock;
        meters.ifAvailable(r -> Gauge.builder("report.inventory.recon.open", open, AtomicLong::get)
                .description("库存每日对账已确认未处置的差异数")
                .register(r));
    }

    /** 对账一个业务日（取数为执行时刻的快照，业务日只用于归档与“连续两日”判定）；返回本次差异（含未确认）。 */
    @Transactional
    public List<Diff> run(LocalDate businessDay) {
        InventoryReconQueries.Facts f = queries.load();
        List<Diff> diffs = new java.util.ArrayList<>(
                InventoryReconRules.compare(f.stock(), f.ledger(), f.pendingByOffer(), f.unshipped()));
        InventoryReconQueries.Valuation v = f.valuation();
        if (v != null) {
            InventoryReconRules.valuation(
                            v.book(),
                            v.stockValue(),
                            InventoryReconRules.valuationTolerance(v.costLines(), v.recomputedUnits()))
                    .ifPresent(diffs::add);
        }
        Set<String> previous = new HashSet<>(mapper.keysOf(businessDay.minusDays(1)));
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        mapper.deleteOpen(businessDay);
        int confirmed = 0;
        for (Diff d : diffs) {
            boolean ok = InventoryReconRules.confirmed(d, previous);
            mapper.insert(
                    ids.nextId(),
                    businessDay,
                    d.type().name(),
                    d.key().offerId(),
                    d.key().warehouseId(),
                    d.expected(),
                    d.actual(),
                    d.detail(),
                    ok,
                    now);
            if (ok) {
                confirmed++;
                log.warn(
                        "ALERT inventory reconciliation diff: day={} type={} offer={} warehouse={} expected={} actual={} {}",
                        businessDay,
                        d.type(),
                        d.key().offerId(),
                        d.key().warehouseId(),
                        d.expected().toPlainString(),
                        d.actual().toPlainString(),
                        d.detail());
            }
        }
        int stale = resolveStale(businessDay, diffs, now);
        open.set(mapper.openConfirmed());
        log.info(
                "inventory reconciliation {}: {} diffs, {} confirmed, {} earlier diffs resolved",
                businessDay,
                diffs.size(),
                confirmed,
                stale);
        return diffs;
    }

    /**
     * 对账是当前时点的快照：早于本业务日、仍为 OPEN、而本次快照里已不再出现同一键的差异，说明已经消除（数据修正或规则修正，如 UAT E18 / E20），
     * 条件更新为 RESOLVED（变更 iteration-5 #723）；本次仍出现的保持 OPEN。不删除历史行。
     */
    int resolveStale(LocalDate businessDay, List<Diff> current, LocalDateTime now) {
        Set<String> keys = new HashSet<>();
        for (Diff d : current) {
            keys.add(InventoryReconRules.keyOf(d.type().name(), d.key()));
        }
        int n = 0;
        for (InventoryReconMapper.OpenKeyRow r : mapper.openBefore(businessDay)) {
            if (!keys.contains(r.diffKey) && mapper.resolveIfOpen(r.id, now) == 1) {
                n++;
            }
        }
        return n;
    }

    /** 已确认未处置的差异数（工作台待办）。 */
    public long openConfirmed() {
        return mapper.openConfirmed();
    }
}
