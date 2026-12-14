package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.inventory.ReturnRestocked;
import com.yuanyuan.events.inventory.StockValueChanged;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.StockApi.ReshipDeductCommand;
import com.yuanyuan.inventory.api.StockApi.ReshipLine;
import com.yuanyuan.inventory.api.StockApi.RestoreCommand;
import com.yuanyuan.inventory.api.StockApi.ShipToDto;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.LineItemType;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.domain.WarehouseType;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 逆向的库存操作（StockApi.restore / releaseUnshipped / deductForReship；库存“服务接口”，专题 05-废单与资源补偿、
 * 10-交易状态机与钱货一致性“先锁货再退钱”）：未出库退款释放 committed、退货入仓回补 available / defective、
 * 拒付败诉释放未出库数量、补发按规则链选仓直接扣减。幂等先查流水（唯一键 biz_type + biz_no + item_id + warehouse_id），
 * 不开事务、不吞唯一键冲突，由 {@link StockOrderService} 的调用方事务承载。
 */
@Component
class StockReturns {

    private final StockLedger ledger;
    private final Warehouses warehouses;
    private final StockLogMapper logs;
    private final OrderAllocationMapper allocations;
    private final SourcingEngine engine;
    private final Allocations allocs;
    private final SourcingLogWriter logWriter;
    private final InventoryMiscMapper misc;
    private final ApplicationEventPublisher events;
    private final StockValuation valuation;

    StockReturns(
            StockLedger ledger,
            Warehouses warehouses,
            StockLogMapper logs,
            OrderAllocationMapper allocations,
            SourcingEngine engine,
            Allocations allocs,
            SourcingLogWriter logWriter,
            InventoryMiscMapper misc,
            ApplicationEventPublisher events,
            StockValuation valuation) {
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.logs = logs;
        this.allocations = allocations;
        this.engine = engine;
        this.allocs = allocs;
        this.logWriter = logWriter;
        this.misc = misc;
        this.events = events;
        this.valuation = valuation;
    }

    /**
     * 拒付败诉取消子单：释放全部已扣减未出库的数量（committed → available，流水 RESTORE / DISPUTE_LOST）。
     * 按 (offer, 仓) 升序加锁，与预占、扣减、出库同一顺序，避免与并发的库存操作死锁；同一 (item, 仓) 的多条分配
     * （原单与补发）汇总成一条流水——流水唯一键是 (RESTORE, bizNo, itemId, warehouseId)，逐条写会让第二条被幂等检查跳过、
     * committed 永远不释放（全面 review 缺陷）。
     */
    BigDecimal releaseUnshipped(String bizNo, String orderNo) {
        if (bizNo == null || bizNo.isBlank() || bizNo.length() > 64 || orderNo == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<OrderAllocationRow> open = allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", orderNo)
                        .eq("status", AllocationStatus.DEDUCTED.name())
                        .orderByAsc("id"))
                .stream()
                .filter(a -> a.remainingCommitted().signum() > 0)
                .filter(a -> logs.exists(StockBizType.RESTORE.name(), bizNo, a.itemId, a.warehouseId) == 0)
                .toList();
        BigDecimal total = BigDecimal.ZERO;
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g :
                Allocations.byStockRow(open, a -> a.offerId, a -> a.warehouseId).values()) {
            StockRow row = ledger.lock(g.getFirst().offerId, g.getFirst().warehouseId);
            if (row == null) {
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            Map<Long, BigDecimal> qtyByItem = new LinkedHashMap<>();
            g.forEach(a -> qtyByItem.merge(a.itemId, a.remainingCommitted(), BigDecimal::add));
            ledger.apply(
                    row,
                    StockBizType.RESTORE,
                    bizNo,
                    qtyByItem.entrySet().stream()
                            .map(e -> new StockLedger.Part(e.getKey(), StockDelta.releaseCommitted(e.getValue(), true)))
                            .toList(),
                    StockOrderService.SYSTEM,
                    "DISPUTE_LOST",
                    null);
            for (OrderAllocationRow a : g) {
                BigDecimal qty = a.remainingCommitted();
                AllocationStatus to =
                        a.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.RELEASED;
                allocs.transition(
                        a, AllocationStatus.DEDUCTED, to, a.shippedQuantity, a.releasedQuantity.add(qty), now);
                total = total.add(qty);
            }
        }
        return total;
    }

    /**
     * 售后回补库存（按售后单、行、仓幂等；可二次销售记 RESTORE，否则 RESTORE_DEFECTIVE）：
     *
     * 该行在该仓还有足量未出库的已扣减分配时，视为发货前退款，释放 committed 并推进分配状态（全部释放为 RELEASED，部分出过库的为 SHIPPED）。
     * 否则按退货入仓：要求该行出过库、且退货仓不是供应商虚拟仓；按原出库成本（直发行取采购货款单价）入账，可二次销售的重估成本，并发
     * ReturnRestocked。退货仓没有该 offer 的库存行时先建一行。
     */
    void restore(RestoreCommand cmd) {
        StockOrderService.requireWholePositive(cmd.quantity());
        StockBizType type = cmd.resellable() ? StockBizType.RESTORE : StockBizType.RESTORE_DEFECTIVE;
        if (logs.exists(type.name(), cmd.aftersaleNo(), cmd.itemId(), cmd.warehouseId()) > 0) {
            return; // 幂等
        }
        List<OrderAllocationRow> all = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("order_no", cmd.orderNo())
                .eq("item_id", cmd.itemId())
                .orderByAsc("source_biz_no")
                .orderByAsc("id"));
        if (all.isEmpty()) {
            throw new BizException(InventoryError.INV_ALLOCATION_NOT_FOUND);
        }
        BigDecimal qty = cmd.quantity().value();
        OrderAllocationRow unshipped = unshippedAllocation(all, cmd, qty);
        if (unshipped == null && all.stream().noneMatch(a -> a.shippedQuantity.signum() > 0)) {
            // 没有出过库的货不能按退货入仓回补（否则凭空增加库存）
            throw new BizException(InventoryError.INV_ALLOCATION_STATE);
        }
        OrderAllocationRow ref = all.getFirst();
        if (unshipped == null && WarehouseType.isSupplier(misc.warehouseType(cmd.warehouseId()))) {
            // 已发出的货不能退回供应商虚拟仓（直发退货回平台自己的退货地址，供应链 S1）；未发货仅退款释放 committed 不受影响
            throw new BizException(InventoryError.INV_SUPPLIER_WAREHOUSE_RESTORE);
        }
        StockRow row = lockOrCreateRow(cmd, ref);
        StockDelta delta = unshipped != null
                ? StockDelta.releaseCommitted(qty, cmd.resellable())
                : StockDelta.returnInbound(qty, cmd.resellable());
        ReturnCost cost = returnCost(cmd, unshipped);
        BigDecimal unitCost = cost.unitCost();
        if (unshipped == null && cmd.resellable()) {
            revalue(cmd, ref, qty, unitCost);
        }
        ledger.apply(
                row,
                type,
                cmd.aftersaleNo(),
                List.of(new StockLedger.Part(cmd.itemId(), delta)),
                StockOrderService.SYSTEM,
                unshipped != null ? "REFUND_BEFORE_SHIP" : "RETURN_INBOUND",
                unitCost);
        if (unshipped == null) {
            publishRestocked(cmd, ref, qty, cost);
        }
        if (unshipped != null) {
            advanceUnshipped(unshipped, qty);
        }
    }

    /** 退货入仓的单位成本与其中的采购货款单价（直发行用；不为空表示成本来自采购货款）。未出库释放两者都为空。 */
    private record ReturnCost(BigDecimal supplierCost, BigDecimal unitCost) {}

    /** 找该行在该仓、未出库数量足够的已扣减分配（发货前退款）；没有返回 null。 */
    private static OrderAllocationRow unshippedAllocation(
            List<OrderAllocationRow> all, RestoreCommand cmd, BigDecimal qty) {
        return all.stream()
                .filter(a -> AllocationStatus.DEDUCTED.name().equals(a.status))
                .filter(a -> a.warehouseId == cmd.warehouseId())
                .filter(a -> a.remainingCommitted().compareTo(qty) >= 0)
                .findFirst()
                .orElse(null);
    }

    /** 锁退货仓的库存行；没有该 offer 的行时先建一行（seller / product 取自分配）。 */
    private StockRow lockOrCreateRow(RestoreCommand cmd, OrderAllocationRow ref) {
        StockRow row = ledger.lock(ref.offerId, cmd.warehouseId());
        if (row == null) {
            // 退货仓没有该 offer 的库存行：先建（seller / product 取自分配）
            warehouses.ofSeller(ref.sellerId, cmd.warehouseId());
            row = ledger.createZeroRow(ref.sellerId, ref.offerId, ref.productId, cmd.warehouseId())
                    .row();
        }
        return row;
    }

    /** 定退货入仓的单位成本：先取该订单行原出库成本，没有时（直发行）取采购货款单价；未出库释放不涉及成本。 */
    private ReturnCost returnCost(RestoreCommand cmd, OrderAllocationRow unshipped) {
        // 退货入仓按该订单行原出库成本记流水 unit_cost（变更 iteration-4 #400）；未出库释放不涉及成本
        BigDecimal stockCost = unshipped != null ? null : logs.shippedUnitCost(cmd.itemId());
        // 直发行从虚拟仓出库、流水无成本：按采购货款单价（平台 SPI S11，platform-spi #923）
        BigDecimal supplierCost =
                unshipped != null || stockCost != null ? null : misc.dropshipUnitCost(cmd.orderNo(), cmd.itemId());
        BigDecimal unitCost = stockCost != null ? stockCost : supplierCost;
        return new ReturnCost(supplierCost, unitCost);
    }

    /** 发布 ReturnRestocked（退货入仓，带单位成本、成本金额与成本来源）。 */
    private void publishRestocked(RestoreCommand cmd, OrderAllocationRow ref, BigDecimal qty, ReturnCost cost) {
        BigDecimal unitCost = cost.unitCost();
        events.publishEvent(new ReturnRestocked(
                DomainEvent.newEventId(),
                cmd.aftersaleNo(),
                ledger.now().toInstant(ZoneOffset.UTC),
                cmd.aftersaleNo(),
                cmd.orderNo(),
                ref.sellerId,
                cmd.itemId(),
                ref.offerId,
                cmd.warehouseId(),
                qty,
                unitCost,
                unitCost == null ? null : StockOrderService.costOf(unitCost, qty, misc.costCurrency(ref.offerId)),
                cmd.resellable(),
                cost.supplierCost() != null ? ReturnRestocked.COST_SUPPLIER : ReturnRestocked.COST_STOCK,
                cmd.bizCode()));
    }

    /** 发货前退款后推进分配：未出库数量释放完时，出过库的记 SHIPPED、否则 RELEASED，仍有剩余保持 DEDUCTED。 */
    private void advanceUnshipped(OrderAllocationRow unshipped, BigDecimal qty) {
        BigDecimal released = unshipped.releasedQuantity.add(qty);
        boolean done = unshipped
                        .quantity
                        .subtract(unshipped.shippedQuantity)
                        .subtract(released)
                        .signum()
                == 0;
        AllocationStatus to = !done
                ? AllocationStatus.DEDUCTED
                : unshipped.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.RELEASED;
        allocs.transition(unshipped, AllocationStatus.DEDUCTED, to, unshipped.shippedQuantity, released, ledger.now());
    }

    List<AllocationView> deductForReship(ReshipDeductCommand cmd) {
        if (cmd.aftersaleNo() == null
                || cmd.aftersaleNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        List<OrderAllocationRow> existing = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("source_biz_no", cmd.aftersaleNo())
                .orderByAsc("id"));
        if (!existing.isEmpty()) {
            return existing.stream().map(a -> allocs.view(a, cache)).toList();
        }
        cmd.lines().forEach(l -> StockOrderService.requireWholePositive(l.quantity()));
        List<RuleChainSourcing.Line> lines = cmd.lines().stream()
                .map(l -> new RuleChainSourcing.Line(
                        cmd.orderNo(),
                        l.itemId(),
                        false,
                        null,
                        l.offerId(),
                        l.quantity().value(),
                        null,
                        null,
                        null))
                .toList();
        ShipToDto to = cmd.shipTo();
        SourcingEngine.Outcome out = engine.run(new SourcingEngine.Input(
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                to == null ? null : to.state(),
                lines,
                true,
                null,
                to == null ? null : to.regionCode()));
        RuleChainSourcing.Plan plan = out.plan();
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        allocs.applyPlan(out, plan.allocations(), StockBizType.RESHIP_DEDUCT, cmd.aftersaleNo());
        LocalDateTime now = ledger.now();
        cache.putAll(out.warehouses());
        List<OrderAllocationRow> created = insertReshipAllocations(cmd, plan, now);
        logWriter.write(
                cmd.aftersaleNo(),
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                out,
                plan,
                SourcingLogWriter.resultJson("RESHIP", created, List.of(), false, plan.split(), plan.fallbackUsed()),
                now);
        return created.stream().map(a -> allocs.view(a, cache)).toList();
    }

    /** 补发分配：直接为 DEDUCTED，source_biz_no = 售后单号（与原单分配区分，幂等键），父单号沿用原单分配。 */
    /**
     * 可售退货回到在库（切片 D2，变更 iteration-4 #406，取代 #401④）：按原出库成本把回补数量计入移动加权均价（数量变更之前调用），
     * 使“在库数量 × 均价”与账面（ReturnRestocked 按原出库成本借 INVENTORY_ASSET）一致；第一次定价时已在库的无成本数量一并计价
     * （COST_ADOPTION）。原出库没有成本（出库时 offer 尚无单价）时冲回凭证不出，回补数量按当前均价计价补记（COST_ADOPTION）。
     * 残次退货不计价（残次零账面，成本留在 COGS 作为损失）。直发退货的 shippedCost 为采购货款单价（S11）。
     */
    private void revalue(RestoreCommand cmd, OrderAllocationRow ref, BigDecimal qty, BigDecimal shippedCost) {
        List<StockValueChanged.Line> lines = new ArrayList<>();
        if (shippedCost != null) {
            BigDecimal adopted = valuation.receive(ref.offerId, ref.sellerId, qty, shippedCost);
            lines.add(StockValuation.line(
                    ref.offerId, cmd.warehouseId(), StockValueChanged.COST_ADOPTION, adopted, shippedCost));
        } else {
            lines.add(StockValuation.line(
                    ref.offerId,
                    cmd.warehouseId(),
                    StockValueChanged.COST_ADOPTION,
                    qty,
                    valuation.average(ref.offerId)));
        }
        valuation.publish(cmd.aftersaleNo(), ref.sellerId, "RETURN", lines);
    }

    private List<OrderAllocationRow> insertReshipAllocations(
            ReshipDeductCommand cmd, RuleChainSourcing.Plan plan, LocalDateTime now) {
        String parent = allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", cmd.orderNo())
                        .eq("source_biz_no", "")
                        .last("LIMIT 1"))
                .stream()
                .map(a -> a.parentOrderNo)
                .findFirst()
                .orElse(cmd.orderNo());
        Map<Long, ReshipLine> byItem = new HashMap<>();
        cmd.lines().forEach(l -> byItem.put(l.itemId(), l));
        List<OrderAllocationRow> created = new ArrayList<>();
        for (RuleChainSourcing.Allocation al : plan.allocations()) {
            ReshipLine l = byItem.get(al.line().itemId());
            OrderAllocationRow a = Allocations.newRow(
                    parent,
                    cmd.orderNo(),
                    l.itemId(),
                    LineItemType.GOODS.name(),
                    null,
                    cmd.sellerId(),
                    l.offerId(),
                    l.productId(),
                    al.warehouseId(),
                    l.quantity().value(),
                    AllocationStatus.DEDUCTED,
                    cmd.aftersaleNo(),
                    now);
            allocations.insert(a);
            created.add(a);
        }
        return created;
    }
}
