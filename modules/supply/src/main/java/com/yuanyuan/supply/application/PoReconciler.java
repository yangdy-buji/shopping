package com.yuanyuan.supply.application;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplierShipment;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 订单对账（worker supply.po-reconcile 每 15 分钟；供应链页「对账 → 订单」）：受理后未终态的采购单按连接分批（≤ 100）{@code getBatch}
 * （提供方不支持时逐单 {@code get}），与本地状态比对后补推进并补发缺失事件：履约中、发现的运单（同 Webhook 的发货登记，按运单号幂等）、签收、
 * 供应商侧取消（开工单）。查询类调用不经熔断；失败只记日志，下一轮再来。
 */
@Component
public class PoReconciler {

    private static final Logger log = LoggerFactory.getLogger(PoReconciler.class);

    static final int BATCH = 100;

    private final PurchaseOrderRepository pos;
    private final PurchaseOrderQueries poQueries;
    private final PurchaseOrderWriter writer;
    private final ShipmentRecorder shipments;
    private final SupplierEventHandler handler;
    private final SupplyExceptions exceptions;
    private final SupplierCalls calls;
    private final SupplySettings settings;
    private final Clock clock;
    private final TransactionTemplate tx;

    public PoReconciler(
            PurchaseOrderRepository pos,
            PurchaseOrderQueries poQueries,
            PurchaseOrderWriter writer,
            ShipmentRecorder shipments,
            SupplierEventHandler handler,
            SupplyExceptions exceptions,
            SupplierCalls calls,
            SupplySettings settings,
            Clock clock,
            PlatformTransactionManager txm) {
        this.pos = pos;
        this.poQueries = poQueries;
        this.writer = writer;
        this.shipments = shipments;
        this.handler = handler;
        this.exceptions = exceptions;
        this.calls = calls;
        this.settings = settings;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    /** @return 对上的采购单数 */
    public int runDue() {
        if (!settings.enabled()) {
            return 0;
        }
        // 按 id 游标扫完全部受理后未完结的采购单（全局 review，变更 iteration-5 #860）：原先按 updated_at 取前 1000 张，
        // 对账只写调用记录不更新 updated_at，状态不变的单永远排在前面，第 1001 张起从不对账
        int seen = 0;
        long cursor = 0;
        while (true) {
            List<PoRow> page = poQueries.openAfterAcceptance(cursor, SCAN_PAGE);
            Map<String, List<PoRow>> byConnection = page.stream()
                    .filter(p -> p.extOrderId() != null)
                    .collect(Collectors.groupingBy(
                            p -> p.providerCode() + "|" + p.connectionId(), LinkedHashMap::new, Collectors.toList()));
            for (List<PoRow> group : byConnection.values()) {
                for (int i = 0; i < group.size(); i += BATCH) {
                    seen += reconcile(group.subList(i, Math.min(group.size(), i + BATCH)));
                }
            }
            if (page.size() < SCAN_PAGE) {
                return seen;
            }
            cursor = page.getLast().id();
        }
    }

    static final int SCAN_PAGE = 500;

    private int reconcile(List<PoRow> batch) {
        PoRow first = batch.getFirst();
        List<SupplierOrderRef> refs = batch.stream()
                .map(p -> SupplierOrderRef.of(p.extOrderId(), p.poNo()))
                .toList();
        List<SupplierOrderView> views;
        try {
            views = calls.call(first.providerCode(), first.connectionId(), first.bizCode(), (p, ctx) -> {
                try {
                    return p.orders().getBatch(ctx, refs);
                } catch (SpiException e) {
                    if (e.kind() != SpiException.Kind.UNSUPPORTED) {
                        throw e;
                    }
                    List<SupplierOrderView> one = new ArrayList<>();
                    for (SupplierOrderRef r : refs) {
                        one.add(p.orders().get(ctx, r));
                    }
                    return one;
                }
            });
        } catch (SpiException e) {
            log.warn("supply reconcile on {} failed: {} {}", first.connectionId(), e.kind(), e.getMessage());
            return 0;
        }
        Map<String, SupplierOrderView> byPo = new LinkedHashMap<>();
        for (SupplierOrderView v : views) {
            byPo.putIfAbsent(v.ref().purchaseOrderNo(), v);
        }
        int n = 0;
        for (PoRow po : batch) {
            SupplierOrderView v = byPo.get(po.poNo());
            if (v == null) {
                continue;
            }
            n++;
            try {
                tx.executeWithoutResult(s -> apply(pos.findPo(po.id()).orElseThrow(), v));
            } catch (RuntimeException e) {
                log.warn("supply reconcile of {} failed", po.poNo(), e);
            }
        }
        return n;
    }

    private void apply(PoRow po, SupplierOrderView v) {
        for (SupplierShipment s : v.shipments() == null ? List.<SupplierShipment>of() : v.shipments()) {
            shipments.record(pos.findPo(po.id()).orElseThrow(), v.ref().supplierOrderId(), s);
        }
        PoRow cur = pos.findPo(po.id()).orElseThrow();
        PurchaseOrderStatus status = PurchaseOrderStatus.valueOf(cur.status());
        switch (v.status()) {
            case IN_FULFILLMENT, PARTIALLY_SHIPPED, SHIPPED -> {
                if (status == PurchaseOrderStatus.ACCEPTED) {
                    writer.move(cur, PurchaseOrderStatus.IN_FULFILLMENT, PurchaseOrderWriter.keepLoop(cur));
                }
            }
            case DELIVERED -> handler.delivered(cur, v.updatedAt() == null ? clock.instant() : v.updatedAt());
            case CANCELLED, REJECTED -> {
                if (status == PurchaseOrderStatus.ACCEPTED || status == PurchaseOrderStatus.IN_FULFILLMENT) {
                    exceptions.open(
                            cur.supplierId(),
                            SupplyExceptions.SUPPLIER_CANCELLED,
                            SupplyExceptions.REF_PO,
                            cur.poNo(),
                            v.status().name(),
                            "found cancelled by reconciliation");
                }
            }
            default -> {
                // 受理、待付款等：不改变受理后的采购单
            }
        }
        writer.recordCall(cur, "RECONCILE", v.status().name(), v.rawStatus());
    }
}
