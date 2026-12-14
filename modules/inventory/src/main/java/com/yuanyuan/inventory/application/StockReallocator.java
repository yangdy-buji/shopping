package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.inventory.AllocationReallocated;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.StockApi.ReallocateCommand;
import com.yuanyuan.inventory.api.StockApi.ShortageLine;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.domain.WarehouseStatus;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 人工改派（StockApi.reallocate，库存“选仓（订单寻源）”改派；变更 iteration-2 #44）：把一条分配未出库的数量移到同卖家的另一个启用仓。
 * LOCKED 在新仓预占、DEDUCTED 在新仓直接扣减；两行按仓库 id 升序加锁（同一 offer），与选仓的 (offer, 仓) 顺序一致；
 * 幂等键 requestId（REALLOCATE_IN 流水）。不开事务：由 {@link StockOrderService#reallocate} 的调用方事务承载。
 *
 * <p>为什么不重新拆子单：改派发生在下单之后，子单的金额、税与结算已经确定；改派只改分配与库存，履约消费 AllocationReallocated
 * 在新仓新建发货单，同一子单可能因此有第二张发货单（split_by_reallocation，06-交易“拆单”改派）。运费差额由卖家承担，不向买家补收。
 */
@Component
class StockReallocator {

    private final StockLedger ledger;
    private final Warehouses warehouses;
    private final StockLogMapper logs;
    private final OrderAllocationMapper allocations;
    private final Allocations allocs;
    private final SourcingLogWriter logWriter;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    StockReallocator(
            StockLedger ledger,
            Warehouses warehouses,
            StockLogMapper logs,
            OrderAllocationMapper allocations,
            Allocations allocs,
            SourcingLogWriter logWriter,
            ApplicationEventPublisher events,
            Clock clock) {
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.logs = logs;
        this.allocations = allocations;
        this.allocs = allocs;
        this.logWriter = logWriter;
        this.events = events;
        this.clock = clock;
    }

    /**
     * 改派：把一行的未出库数量从原仓移到目标仓（按 requestId 幂等，重放返回目标仓的分配）。原分配须为已锁定或已扣减且仍有未出库数量，
     * 目标仓须为本卖家启用中的仓；移动库存后原分配全部移走时记 SHIPPED（出过库）或 REALLOCATED，部分移走状态不变；目标仓的分配新建或累加，
     * 写改派日志并发 AllocationReallocated。
     */
    AllocationView reallocate(ReallocateCommand cmd) {
        if (cmd.requestId() == null
                || cmd.requestId().isBlank()
                || cmd.requestId().length() > 64
                || cmd.orderNo() == null
                || cmd.orderNo().isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        List<OrderAllocationRow> rows = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("order_no", cmd.orderNo())
                .eq("item_id", cmd.itemId())
                .eq("source_biz_no", "")
                .orderByAsc("id"));
        if (rows.isEmpty()) {
            throw new BizException(InventoryError.INV_ALLOCATION_NOT_FOUND);
        }
        // 幂等先查流水（唯一键只做最后防线，不在事务内吞唯一键冲突）
        if (logs.exists(StockBizType.REALLOCATE_IN.name(), cmd.requestId(), cmd.itemId(), cmd.toWarehouseId()) > 0) {
            return rows.stream() // 幂等：同一 requestId 已改派
                    .filter(a -> a.warehouseId == cmd.toWarehouseId())
                    .findFirst()
                    .map(a -> allocs.view(a, cache))
                    .orElseThrow(() -> new BizException(InventoryError.INV_ALLOCATION_STATE));
        }
        OrderAllocationRow source = rows.stream()
                .filter(a -> AllocationStatus.LOCKED.name().equals(a.status)
                        || AllocationStatus.DEDUCTED.name().equals(a.status))
                .filter(a -> a.warehouseId != cmd.toWarehouseId())
                .filter(a -> a.remainingCommitted().signum() > 0)
                .findFirst()
                .orElseThrow(() -> new BizException(InventoryError.INV_ALLOCATION_STATE));
        WarehouseRow target = warehouses.ofSeller(source.sellerId, cmd.toWarehouseId());
        if (!WarehouseStatus.isActive(target.status)) {
            throw new BizException(
                    InventoryError.INV_ALLOCATION_STATE,
                    MessageText.variant(InventoryError.INV_ALLOCATION_STATE, "targetWarehouseInactive"));
        }
        BigDecimal qty = requestedQuantity(cmd, source);
        boolean deducted = AllocationStatus.DEDUCTED.name().equals(source.status);
        String reason = cmd.reason() == null ? null : SourcingLogWriter.truncate(cmd.reason(), 255);
        moveStock(cmd, source, target.id, qty, deducted, reason);
        LocalDateTime now = ledger.now();
        AllocationStatus from = AllocationStatus.valueOf(source.status);
        BigDecimal released = source.releasedQuantity.add(qty);
        boolean rest = source.quantity
                        .subtract(source.shippedQuantity)
                        .subtract(released)
                        .signum()
                > 0;
        // 原分配：还有未出库未改派的数量 → 状态不变；全部移走 → 有过出库记 SHIPPED（已出库部分仍归它），否则 REALLOCATED
        AllocationStatus after = rest
                ? from
                : source.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.REALLOCATED;
        allocs.transition(source, from, after, source.shippedQuantity, released, now);

        OrderAllocationRow dest = upsertDestination(rows, source, target.id, qty, from, deducted, now);
        logWriter.writeReallocation(cmd.requestId(), source, target.id, qty, from, reason, now);
        events.publishEvent(new AllocationReallocated(
                DomainEvent.newEventId(),
                source.orderNo,
                clock.instant(),
                source.orderNo,
                source.itemId,
                source.warehouseId,
                target.id,
                qty,
                cmd.bizCode()));
        cache.put(target.id, target);
        return allocs.view(dest, cache);
    }

    /** 改派数量：为空取原仓尚未出库的全部数量；不得超过它。 */
    private static BigDecimal requestedQuantity(ReallocateCommand cmd, OrderAllocationRow source) {
        BigDecimal open = source.remainingCommitted();
        BigDecimal qty = open;
        if (cmd.quantity() != null) {
            StockOrderService.requireWholePositive(cmd.quantity());
            qty = cmd.quantity().value();
        }
        if (qty.compareTo(open) > 0) {
            throw new BizException(InventoryError.INV_QUANTITY_INVALID);
        }
        return qty;
    }

    /**
     * 原仓释放（LOCKED 释放预占 / DEDUCTED 释放 committed）、新仓占用（预占 / 直接扣减），流水 REALLOCATE_OUT / IN（幂等键 requestId）。
     * 新仓可分配不足抛 StockShortageException（不动任何数量）。
     */
    private void moveStock(
            ReallocateCommand cmd,
            OrderAllocationRow source,
            long targetWarehouseId,
            BigDecimal qty,
            boolean deducted,
            String reason) {
        // 两行按仓库 id 升序加锁（同一 offer），与选仓的 (offer_id, warehouse_id) 顺序一致
        StockRow fromRow = null;
        StockRow toRow = null;
        for (long wh : new long[] {
            Math.min(source.warehouseId, targetWarehouseId), Math.max(source.warehouseId, targetWarehouseId)
        }) {
            if (wh == source.warehouseId) {
                fromRow = allocs.requireRow(source.offerId, wh);
            } else {
                toRow = ledger.lock(source.offerId, wh);
            }
        }
        BigDecimal targetAllocatable =
                toRow == null ? BigDecimal.ZERO : toRow.levels().allocatable(false);
        // 目标仓没有该 offer 的库存行视同可分配为 0（改派不自动建行，须先入库）
        if (toRow == null || targetAllocatable.compareTo(qty) < 0) {
            throw new StockShortageException(List.of(new ShortageLine(
                    source.itemId, source.itemType, source.offerId, new Quantity(qty), targetAllocatable)));
        }
        String operator = "staff:" + cmd.operatorId();
        ledger.apply(
                fromRow,
                StockBizType.REALLOCATE_OUT,
                cmd.requestId(),
                List.of(new StockLedger.Part(
                        source.itemId, deducted ? StockDelta.releaseCommitted(qty, true) : StockDelta.unlock(qty))),
                operator,
                reason,
                null);
        ledger.apply(
                toRow,
                StockBizType.REALLOCATE_IN,
                cmd.requestId(),
                List.of(new StockLedger.Part(
                        source.itemId, deducted ? StockDelta.reshipDeduct(qty) : StockDelta.lock(qty))),
                operator,
                reason,
                null);
    }

    /** 新仓的分配：没有则新建（与原分配同状态）；已有则累加数量，状态须一致（不能把扣减后的数量并进仍在预占的分配）。 */
    private OrderAllocationRow upsertDestination(
            List<OrderAllocationRow> rows,
            OrderAllocationRow source,
            long targetWarehouseId,
            BigDecimal qty,
            AllocationStatus from,
            boolean deducted,
            LocalDateTime now) {
        OrderAllocationRow dest = rows.stream()
                .filter(a -> a.warehouseId.longValue() == targetWarehouseId)
                .findFirst()
                .orElse(null);
        // 已有目标仓的分配行（例如改回原仓）则复用并累加数量，避免同一 (订单行, 仓) 出现多条分配
        if (dest == null) {
            dest = Allocations.newRow(
                    source.parentOrderNo,
                    source.orderNo,
                    source.itemId,
                    source.itemType,
                    source.parentItemId,
                    source.sellerId,
                    source.offerId,
                    source.productId,
                    targetWarehouseId,
                    qty,
                    from,
                    "",
                    now);
            allocations.insert(dest);
        } else {
            boolean conflicting = (AllocationStatus.LOCKED.name().equals(dest.status) && deducted)
                    || (AllocationStatus.DEDUCTED.name().equals(dest.status) && !deducted);
            if (conflicting) {
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            if (allocations.addQuantity(dest.id, dest.version, qty, from.name(), now) == 0) {
                throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
            }
            dest.quantity = dest.quantity.add(qty);
            dest.status = from.name();
            dest.version = dest.version + 1;
        }
        return dest;
    }
}
