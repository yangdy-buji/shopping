package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 订单分配（order_allocation）的共用操作：新建行、按父单读取、状态迁移（条件更新 + version）、视图、加锁读取库存行。
 * 不开事务，始终在 {@link StockOrderService} / {@link StockReallocator} 的调用方事务内执行（不吞唯一键冲突，见模块 CLAUDE.md）。
 *
 * <p>分配是“订单行 → 发货仓”的事实：交易不在订单行上存仓库，履约支付后按分配（getAllocations）按“仓 × 配送方式”生成发货单
 * （04-库存“分配结果与后续”）。状态 LOCKED（预占）→ DEDUCTED（支付后扣减）→ SHIPPED（出库）；关单释放为 RELEASED，改派走为 REALLOCATED。
 * quantity 是原分配数量，shipped_quantity / released_quantity 记分批出库与改派 / 部分释放，剩余未出库 = quantity − shipped − released。
 */
@Component
class Allocations {

    private final OrderAllocationMapper mapper;
    private final StockLedger ledger;
    private final Warehouses warehouses;
    private final InventoryMiscMapper misc;

    Allocations(OrderAllocationMapper mapper, StockLedger ledger, Warehouses warehouses, InventoryMiscMapper misc) {
        this.mapper = mapper;
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.misc = misc;
    }

    /**
     * 把选仓计划落到库存：按 (offer, 仓) 升序汇总条件更新、流水按行记（行已由选仓按同一顺序加锁）。
     * LOCK 为预占（available → locked）；RESHIP_DEDUCT 为补发直接扣减（available → committed，流水记移动加权成本）。
     * 返回落库后是否有行低于低库存阈值（专题 14 lowStock）。
     */
    boolean applyPlan(
            SourcingEngine.Outcome out, List<RuleChainSourcing.Allocation> planned, StockBizType type, String bizNo) {
        boolean lowStock = false;
        for (List<RuleChainSourcing.Allocation> g : byStockRow(
                        planned, al -> al.line().offerId(), RuleChainSourcing.Allocation::warehouseId)
                .values()) {
            StockRow row = out.row(g.getFirst().line().offerId(), g.getFirst().warehouseId());
            ledger.apply(
                    row,
                    type,
                    bizNo,
                    g.stream()
                            .map(al -> new StockLedger.Part(
                                    al.line().itemId(),
                                    type == StockBizType.LOCK
                                            ? StockDelta.lock(al.line().quantity())
                                            : StockDelta.reshipDeduct(al.line().quantity())))
                            .toList(),
                    StockOrderService.SYSTEM,
                    null,
                    type == StockBizType.RESHIP_DEDUCT ? misc.issueCost(row.offerId, row.warehouseId) : null);
            lowStock |= row.levels().isLow(ledger.threshold(row));
        }
        return lowStock;
    }

    /** 库存行键：加锁与条件更新一律按 (offer_id, warehouse_id) 升序，所有写路径同一顺序以免死锁。 */
    record StockKey(long offerId, long warehouseId) implements Comparable<StockKey> {
        private static final Comparator<StockKey> ORDER =
                Comparator.comparingLong(StockKey::offerId).thenComparingLong(StockKey::warehouseId);

        @Override
        public int compareTo(StockKey o) {
            return ORDER.compare(this, o);
        }
    }

    /** 按库存行分组，组按 (offer, 仓) 升序、组内保持原顺序；同一 offer + 仓汇总一次条件更新。 */
    static <T> TreeMap<StockKey, List<T>> byStockRow(
            List<T> rows, ToLongFunction<T> offer, ToLongFunction<T> warehouse) {
        return rows.stream()
                .collect(Collectors.groupingBy(
                        r -> new StockKey(offer.applyAsLong(r), warehouse.applyAsLong(r)),
                        TreeMap::new,
                        Collectors.toList()));
    }

    static OrderAllocationRow newRow(
            String parent,
            String orderNo,
            long itemId,
            String itemType,
            Long parentItemId,
            long sellerId,
            long offerId,
            long productId,
            long warehouseId,
            BigDecimal quantity,
            AllocationStatus status,
            String sourceBizNo,
            LocalDateTime now) {
        OrderAllocationRow a = new OrderAllocationRow();
        a.parentOrderNo = parent;
        a.orderNo = orderNo;
        a.itemId = itemId;
        a.itemType = itemType;
        a.parentItemId = parentItemId;
        a.sellerId = sellerId;
        a.offerId = offerId;
        a.productId = productId;
        a.warehouseId = warehouseId;
        a.quantity = quantity;
        a.shippedQuantity = BigDecimal.ZERO;
        a.releasedQuantity = BigDecimal.ZERO;
        a.status = status.name();
        a.sourceBizNo = sourceBizNo;
        a.version = 0;
        a.createdAt = now;
        a.updatedAt = now;
        return a;
    }

    /** 父单的订单分配（不含补发分配：补发的 source_biz_no 为售后单号）。 */
    List<OrderAllocationRow> byParent(String parent) {
        return mapper.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("parent_order_no", parent)
                .eq("source_biz_no", "")
                .orderByAsc("id"));
    }

    /** SELECT … FOR UPDATE 读库存行；不存在即 INV_STOCK_NOT_FOUND。 */
    StockRow requireRow(long offerId, long warehouseId) {
        StockRow row = ledger.lock(offerId, warehouseId);
        if (row == null) {
            throw new BizException(InventoryError.INV_STOCK_NOT_FOUND);
        }
        return row;
    }

    /** 分配状态迁移：先校验状态机，再按 (from, version) 条件更新，影响 0 行即并发冲突；成功后同步内存行。 */
    void transition(
            OrderAllocationRow a,
            AllocationStatus from,
            AllocationStatus to,
            BigDecimal shipped,
            BigDecimal released,
            LocalDateTime now) {
        AllocationStatus.valueOf(a.status).require(from);
        if (mapper.transition(a.id, from.name(), a.version, to.name(), shipped, released, now) == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        a.status = to.name();
        a.shippedQuantity = shipped;
        a.releasedQuantity = released;
        a.version = a.version + 1;
    }

    /** 分配视图：LOCKED 只展示尚未改派走的数量，其余展示原分配数量。 */
    AllocationView view(OrderAllocationRow a, Map<Long, WarehouseRow> cache) {
        WarehouseRow w = warehouses.cached(cache, a.warehouseId);
        return new AllocationView(
                a.orderNo,
                a.itemId,
                a.itemType,
                a.offerId,
                new Quantity(AllocationStatus.LOCKED.name().equals(a.status) ? a.remainingCommitted() : a.quantity),
                w == null ? null : Warehouses.brief(w),
                a.status);
    }
}
