package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.SingleWarehouseSourcing;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * StockApi 实现（一期单仓）。所有写方法与调用方同一事务（REQUIRED）；幂等先查（分配、流水、墓碑），唯一键只做最后防线，
 * 不在方法内吞掉唯一键冲突（异常穿过事务代理会把调用方事务标记为只回滚）。
 */
@Service
class StockOrderService implements StockApi {

    static final String SYSTEM = "SYSTEM";
    static final Duration TOMBSTONE_TTL = Duration.ofDays(7);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StockLedger ledger;
    private final Warehouses warehouses;
    private final StockMapper stocks;
    private final StockLogMapper logs;
    private final OrderAllocationMapper allocations;
    private final InventoryMiscMapper misc;
    private final IdGenerator ids;

    StockOrderService(
            StockLedger ledger,
            Warehouses warehouses,
            StockMapper stocks,
            StockLogMapper logs,
            OrderAllocationMapper allocations,
            InventoryMiscMapper misc,
            IdGenerator ids) {
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.stocks = stocks;
        this.logs = logs;
        this.allocations = allocations;
        this.misc = misc;
        this.ids = ids;
    }

    // ---------------------------------------------------------------- 预占

    @Override
    @Transactional
    public SourceAndLockResult sourceAndLock(SourceAndLockCommand cmd) {
        validate(cmd);
        String parent = cmd.parentOrderNo();
        if (misc.activeTombstone(parent, ledger.now()) > 0) {
            throw new BizException(InventoryError.INV_ORDER_ABORTED);
        }
        List<OrderAllocationRow> existing = byParent(parent);
        if (!existing.isEmpty()) {
            return replay(parent, existing);
        }
        List<SingleWarehouseSourcing.Line> lines = cmd.lines().stream()
                .map(l -> new SingleWarehouseSourcing.Line(
                        l.orderNo(),
                        l.itemId(),
                        l.itemType(),
                        l.parentItemId(),
                        l.offerId(),
                        l.quantity().value()))
                .toList();
        WarehouseRow wh = warehouses.defaultFor(cmd.sellerId());
        // 按 offer_id 升序加行锁，避免与其他订单死锁；没有默认仓或没有库存行的 offer 可分配量为 0
        TreeMap<Long, StockRow> rows = new TreeMap<>();
        Map<Long, BigDecimal> allocatable = new HashMap<>();
        if (wh != null) {
            for (Long offerId : lines.stream()
                    .map(SingleWarehouseSourcing.Line::offerId)
                    .distinct()
                    .sorted()
                    .toList()) {
                StockRow r = ledger.lock(offerId, wh.id);
                if (r != null && Objects.equals(r.sellerId, cmd.sellerId())) {
                    rows.put(offerId, r);
                    allocatable.put(offerId, r.levels().allocatable(false));
                }
            }
        }
        SingleWarehouseSourcing.Plan plan = SingleWarehouseSourcing.plan(lines, allocatable);
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        Map<Long, LockLine> byItem = cmd.lines().stream()
                .collect(Collectors.toMap(LockLine::itemId, l -> l, (a, b) -> a, LinkedHashMap::new));
        Map<Long, List<SingleWarehouseSourcing.Line>> perOffer = plan.allocated().stream()
                .collect(Collectors.groupingBy(
                        SingleWarehouseSourcing.Line::offerId, TreeMap::new, Collectors.toList()));
        boolean lowStock = false;
        for (Map.Entry<Long, List<SingleWarehouseSourcing.Line>> e : perOffer.entrySet()) {
            StockRow row = rows.get(e.getKey());
            ledger.apply(
                    row,
                    StockBizType.LOCK,
                    parent,
                    e.getValue().stream()
                            .map(l -> new StockLedger.Part(l.itemId(), StockDelta.lock(l.quantity())))
                            .toList(),
                    SYSTEM,
                    null,
                    null);
            lowStock |= row.levels().isLow(ledger.threshold(row));
        }
        LocalDateTime now = ledger.now();
        List<OrderAllocationRow> created = new ArrayList<>();
        for (SingleWarehouseSourcing.Line l : plan.allocated()) {
            LockLine src = byItem.get(l.itemId());
            OrderAllocationRow a = new OrderAllocationRow();
            a.parentOrderNo = parent;
            a.orderNo = l.orderNo();
            a.itemId = l.itemId();
            a.itemType = l.itemType();
            a.parentItemId = l.parentItemId();
            a.sellerId = cmd.sellerId();
            a.offerId = l.offerId();
            a.productId = src.productId();
            a.warehouseId = wh.id;
            a.quantity = l.quantity();
            a.shippedQuantity = BigDecimal.ZERO;
            a.releasedQuantity = BigDecimal.ZERO;
            a.status = AllocationStatus.LOCKED.name();
            a.sourceBizNo = "";
            a.version = 0;
            a.createdAt = now;
            a.updatedAt = now;
            allocations.insert(a);
            created.add(a);
        }
        List<ShortageLine> giftShortages =
                plan.giftShortages().stream().map(StockOrderService::shortage).toList();
        writeSourcingLog(cmd, wh, created, giftShortages, lowStock, now);
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        if (wh != null) {
            cache.put(wh.id, wh);
        }
        return new SourceAndLockResult(
                parent,
                created.stream().map(a -> view(a, cache)).toList(),
                false,
                lowStock,
                plan.onlyGiftShort(),
                giftShortages);
    }

    private void validate(SourceAndLockCommand cmd) {
        if (cmd.parentOrderNo() == null
                || cmd.parentOrderNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        for (LockLine l : cmd.lines()) {
            if ("SERVICE".equals(l.itemType())) {
                throw new BizException(InventoryError.INV_SERVICE_NOT_STOCKED);
            }
            if (!"GOODS".equals(l.itemType()) && !"GIFT".equals(l.itemType())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "itemType must be GOODS or GIFT.");
            }
            requireWholePositive(l.quantity());
        }
        if (cmd.lines().stream().map(LockLine::itemId).distinct().count()
                != cmd.lines().size()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Duplicate itemId.");
        }
    }

    static void requireWholePositive(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new BizException(InventoryError.INV_QUANTITY_INVALID);
        }
    }

    private SourceAndLockResult replay(String parent, List<OrderAllocationRow> existing) {
        List<ShortageLine> gifts = new ArrayList<>();
        boolean lowStock = false;
        String stored = misc.lastSourcingResult(parent);
        if (stored != null) {
            JsonNode n = JSON.readTree(stored);
            lowStock = n.path("lowStock").asBoolean(false);
            for (JsonNode g : n.path("giftShortages")) {
                gifts.add(new ShortageLine(
                        Long.parseLong(g.path("itemId").asString()),
                        g.path("itemType").asString(),
                        Long.parseLong(g.path("offerId").asString()),
                        Quantity.of(g.path("requested").asString()),
                        new BigDecimal(g.path("allocatable").asString())));
            }
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        return new SourceAndLockResult(
                parent, existing.stream().map(a -> view(a, cache)).toList(), false, lowStock, !gifts.isEmpty(), gifts);
    }

    private void writeSourcingLog(
            SourceAndLockCommand cmd,
            WarehouseRow wh,
            List<OrderAllocationRow> created,
            List<ShortageLine> gifts,
            boolean lowStock,
            LocalDateTime now) {
        ObjectNode result = JSON.createObjectNode();
        ArrayNode allocs = result.putArray("allocations");
        for (OrderAllocationRow a : created) {
            allocs.addObject()
                    .put("orderNo", a.orderNo)
                    .put("itemId", String.valueOf(a.itemId))
                    .put("offerId", String.valueOf(a.offerId))
                    .put("warehouseId", String.valueOf(a.warehouseId))
                    .put("quantity", a.quantity.stripTrailingZeros().toPlainString());
        }
        ArrayNode giftArr = result.putArray("giftShortages");
        for (ShortageLine g : gifts) {
            giftArr.addObject()
                    .put("itemId", String.valueOf(g.itemId()))
                    .put("itemType", g.itemType())
                    .put("offerId", String.valueOf(g.offerId()))
                    .put("requested", g.requested().toString())
                    .put("allocatable", g.allocatable().stripTrailingZeros().toPlainString());
        }
        result.put("lowStock", lowStock);
        ArrayNode candidates = JSON.createArrayNode();
        if (wh != null) {
            candidates.addObject().put("warehouseId", String.valueOf(wh.id)).put("code", wh.code);
        }
        ArrayNode trace = JSON.createArrayNode();
        trace.addObject().put("ruleCode", "SINGLE_CANDIDATE").put("reason", "only one candidate warehouse");
        ShipToDto to = cmd.shipTo();
        misc.insertSourcingLog(
                ids.nextId(),
                cmd.parentOrderNo(),
                cmd.sellerId(),
                to == null || to.postalCode() == null ? "" : truncate(to.postalCode(), 10),
                to == null || to.state() == null ? "" : truncate(to.state(), 2),
                candidates.toString(),
                trace.toString(),
                result.toString(),
                now);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static ShortageLine shortage(SingleWarehouseSourcing.Shortage s) {
        return new ShortageLine(
                s.line().itemId(),
                s.line().itemType(),
                s.line().offerId(),
                new Quantity(s.line().quantity()),
                s.allocatable());
    }

    // ---------------------------------------------------------------- 预演

    @Override
    @Transactional(readOnly = true)
    public PreviewSourcingResult previewSourcing(PreviewSourcingQuery query) {
        if (query.lines() == null || query.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        WarehouseRow wh = warehouses.defaultFor(query.sellerId());
        Map<Long, BigDecimal> allocatable = new HashMap<>();
        boolean lowStock = false;
        if (wh != null) {
            List<Long> offerIds =
                    query.lines().stream().map(PreviewLine::offerId).distinct().toList();
            for (StockRow r : stocks.selectList(new QueryWrapper<StockRow>()
                    .eq("seller_id", query.sellerId())
                    .eq("warehouse_id", wh.id)
                    .in("offer_id", offerIds))) {
                allocatable.put(r.offerId, r.levels().allocatable(false));
                lowStock |= r.levels().isLow(ledger.threshold(r));
            }
        }
        List<SingleWarehouseSourcing.Line> lines = new ArrayList<>();
        for (int i = 0; i < query.lines().size(); i++) {
            PreviewLine p = query.lines().get(i);
            requireWholePositive(p.quantity());
            lines.add(new SingleWarehouseSourcing.Line(
                    null,
                    i,
                    p.parentOfferId() == null ? "GOODS" : "GIFT",
                    null,
                    p.offerId(),
                    p.quantity().value()));
        }
        SingleWarehouseSourcing.Plan plan = SingleWarehouseSourcing.plan(lines, allocatable);
        List<Long> okItems = plan.allocated().stream()
                .map(SingleWarehouseSourcing.Line::itemId)
                .toList();
        List<PreviewAllocation> result = new ArrayList<>();
        for (SingleWarehouseSourcing.Line l : lines) {
            boolean ok = okItems.contains(l.itemId());
            result.add(new PreviewAllocation(l.offerId(), ok ? wh.id : null, ok));
        }
        return new PreviewSourcingResult(
                result, wh == null ? List.of() : List.of(Warehouses.brief(wh)), plan.fulfilled(), false, lowStock);
    }

    // ---------------------------------------------------------------- 释放

    @Override
    @Transactional
    public void unlock(UnlockCommand cmd) {
        String parent = cmd.parentOrderNo();
        if (parent == null || parent.isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<OrderAllocationRow> all = byParent(parent);
        boolean whole = cmd.orderNos() == null || cmd.orderNos().isEmpty();
        List<OrderAllocationRow> targets = all.stream()
                .filter(a -> AllocationStatus.LOCKED.name().equals(a.status))
                .filter(a -> whole || cmd.orderNos().contains(a.orderNo))
                .toList();
        release(targets, StockBizType.UNLOCK, parent, cmd.reason());
        if (whole || all.isEmpty()) {
            LocalDateTime now = ledger.now();
            misc.upsertTombstone(
                    parent, truncate(cmd.reason() == null ? "" : cmd.reason(), 64), now, now.plus(TOMBSTONE_TTL));
        }
    }

    /** LOCKED 分配释放回可售：按 (offer, 仓) 升序加锁与条件更新，流水按行记。 */
    private void release(List<OrderAllocationRow> targets, StockBizType type, String bizNo, String reason) {
        Map<String, List<OrderAllocationRow>> groups = targets.stream()
                .collect(Collectors.groupingBy(
                        a -> String.format("%020d:%020d", a.offerId, a.warehouseId),
                        TreeMap::new,
                        Collectors.toList()));
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g : groups.values()) {
            StockRow row = requireRow(g.get(0).offerId, g.get(0).warehouseId);
            ledger.apply(
                    row,
                    type,
                    bizNo,
                    g.stream()
                            .map(a -> new StockLedger.Part(a.itemId, StockDelta.unlock(a.quantity)))
                            .toList(),
                    SYSTEM,
                    reason,
                    null);
            for (OrderAllocationRow a : g) {
                transition(
                        a,
                        AllocationStatus.LOCKED,
                        AllocationStatus.RELEASED,
                        a.shippedQuantity,
                        a.releasedQuantity,
                        now);
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public LockStatusView getLockByOrder(String parentOrderNo) {
        List<OrderAllocationRow> all = byParent(parentOrderNo);
        boolean aborted = misc.activeTombstone(parentOrderNo, ledger.now()) > 0;
        String status;
        if (all.isEmpty()) {
            status = aborted ? "RELEASED" : "NONE";
        } else if (all.stream().anyMatch(a -> AllocationStatus.LOCKED.name().equals(a.status))) {
            status = "LOCKED";
        } else if (all.stream()
                .anyMatch(a -> AllocationStatus.DEDUCTED.name().equals(a.status)
                        || AllocationStatus.SHIPPED.name().equals(a.status))) {
            status = "CONFIRMED";
        } else {
            status = "RELEASED";
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        return new LockStatusView(
                parentOrderNo, status, all.stream().map(a -> view(a, cache)).toList(), aborted);
    }

    // ---------------------------------------------------------------- 扣减、出库

    @Override
    @Transactional
    public void deduct(DeductCommand cmd) {
        List<OrderAllocationRow> all = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("order_no", cmd.orderNo())
                .eq("source_biz_no", "")
                .orderByAsc("id"));
        if (all.isEmpty()) {
            throw new BizException(InventoryError.INV_ALLOCATION_NOT_FOUND);
        }
        List<OrderAllocationRow> locked = all.stream()
                .filter(a -> AllocationStatus.LOCKED.name().equals(a.status))
                .toList();
        if (locked.isEmpty()) {
            if (all.stream().allMatch(a -> AllocationStatus.RELEASED.name().equals(a.status))) {
                // 关单释放后迟到的支付：不再扣减，由支付自动退款
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            return; // 已扣减：幂等
        }
        Map<String, List<OrderAllocationRow>> groups = locked.stream()
                .collect(Collectors.groupingBy(
                        a -> String.format("%020d:%020d", a.offerId, a.warehouseId),
                        TreeMap::new,
                        Collectors.toList()));
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g : groups.values()) {
            StockRow row = requireRow(g.get(0).offerId, g.get(0).warehouseId);
            ledger.apply(
                    row,
                    StockBizType.DEDUCT,
                    cmd.orderNo(),
                    g.stream()
                            .map(a -> new StockLedger.Part(a.itemId, StockDelta.deduct(a.quantity)))
                            .toList(),
                    SYSTEM,
                    null,
                    null);
            for (OrderAllocationRow a : g) {
                transition(
                        a,
                        AllocationStatus.LOCKED,
                        AllocationStatus.DEDUCTED,
                        a.shippedQuantity,
                        a.releasedQuantity,
                        now);
            }
        }
    }

    @Override
    @Transactional
    public void ship(ShipCommand cmd) {
        if (cmd.deliveryNo() == null
                || cmd.deliveryNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        // 按 (offer_id, warehouse_id) 升序加行锁，与预占、扣减同一顺序，避免死锁
        Map<Long, Long> offerByItem = new HashMap<>();
        for (OrderAllocationRow a :
                allocations.selectList(new QueryWrapper<OrderAllocationRow>().eq("order_no", cmd.orderNo()))) {
            offerByItem.putIfAbsent(a.itemId, a.offerId);
        }
        List<ShipLine> sorted = new ArrayList<>(cmd.lines());
        sorted.sort(Comparator.comparingLong((ShipLine l) -> offerByItem.getOrDefault(l.itemId(), Long.MAX_VALUE))
                .thenComparingLong(ShipLine::warehouseId)
                .thenComparingLong(ShipLine::itemId));
        LocalDateTime now = ledger.now();
        for (ShipLine line : sorted) {
            requireWholePositive(line.quantity());
            if (logs.exists(StockBizType.SHIP.name(), cmd.deliveryNo(), line.itemId(), line.warehouseId()) > 0) {
                continue; // 幂等：该发货单的该行已出库
            }
            List<OrderAllocationRow> open = allocations
                    .selectList(new QueryWrapper<OrderAllocationRow>()
                            .eq("order_no", cmd.orderNo())
                            .eq("item_id", line.itemId())
                            .eq("warehouse_id", line.warehouseId())
                            .eq("status", AllocationStatus.DEDUCTED.name())
                            .orderByAsc("source_biz_no")
                            .orderByAsc("id"))
                    .stream()
                    .filter(a -> a.remainingCommitted().signum() > 0)
                    .toList();
            if (open.isEmpty()) {
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            BigDecimal qty = line.quantity().value();
            BigDecimal remaining =
                    open.stream().map(OrderAllocationRow::remainingCommitted).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (qty.compareTo(remaining) > 0) {
                throw new BizException(InventoryError.INV_SHIP_EXCEEDS);
            }
            StockRow row = requireRow(open.get(0).offerId, line.warehouseId());
            ledger.apply(
                    row,
                    StockBizType.SHIP,
                    cmd.deliveryNo(),
                    List.of(new StockLedger.Part(line.itemId(), StockDelta.ship(qty))),
                    SYSTEM,
                    null,
                    misc.avgCost(row.offerId));
            BigDecimal left = qty;
            for (OrderAllocationRow a : open) {
                if (left.signum() == 0) {
                    break;
                }
                BigDecimal take = left.min(a.remainingCommitted());
                left = left.subtract(take);
                BigDecimal shipped = a.shippedQuantity.add(take);
                boolean done = a.quantity
                                .subtract(shipped)
                                .subtract(a.releasedQuantity)
                                .signum()
                        == 0;
                transition(
                        a,
                        AllocationStatus.DEDUCTED,
                        done ? AllocationStatus.SHIPPED : AllocationStatus.DEDUCTED,
                        shipped,
                        a.releasedQuantity,
                        now);
            }
        }
    }

    // ---------------------------------------------------------------- 回补、补发

    @Override
    @Transactional
    public void restore(RestoreCommand cmd) {
        requireWholePositive(cmd.quantity());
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
        OrderAllocationRow unshipped = all.stream()
                .filter(a -> AllocationStatus.DEDUCTED.name().equals(a.status))
                .filter(a -> a.warehouseId == cmd.warehouseId())
                .filter(a -> a.remainingCommitted().compareTo(qty) >= 0)
                .findFirst()
                .orElse(null);
        if (unshipped == null && all.stream().noneMatch(a -> a.shippedQuantity.signum() > 0)) {
            // 没有出过库的货不能按退货入仓回补（否则凭空增加库存）
            throw new BizException(InventoryError.INV_ALLOCATION_STATE);
        }
        OrderAllocationRow ref = all.get(0);
        StockRow row = ledger.lock(ref.offerId, cmd.warehouseId());
        if (row == null) {
            // 退货仓没有该 offer 的库存行：先建（seller / product 取自分配）
            warehouses.ofSeller(ref.sellerId, cmd.warehouseId());
            row = ledger.createZeroRow(ref.sellerId, ref.offerId, ref.productId, cmd.warehouseId())
                    .row();
        }
        StockDelta delta = unshipped != null
                ? StockDelta.releaseCommitted(qty, cmd.resellable())
                : StockDelta.returnInbound(qty, cmd.resellable());
        ledger.apply(
                row,
                type,
                cmd.aftersaleNo(),
                List.of(new StockLedger.Part(cmd.itemId(), delta)),
                SYSTEM,
                unshipped != null ? "REFUND_BEFORE_SHIP" : "RETURN_INBOUND",
                null);
        if (unshipped != null) {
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
            transition(unshipped, AllocationStatus.DEDUCTED, to, unshipped.shippedQuantity, released, ledger.now());
        }
    }

    @Override
    @Transactional
    public List<AllocationView> deductForReship(ReshipDeductCommand cmd) {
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
            return existing.stream().map(a -> view(a, cache)).toList();
        }
        cmd.lines().forEach(l -> requireWholePositive(l.quantity()));
        WarehouseRow wh = warehouses.defaultFor(cmd.sellerId());
        List<SingleWarehouseSourcing.Line> lines = cmd.lines().stream()
                .map(l -> new SingleWarehouseSourcing.Line(
                        cmd.orderNo(),
                        l.itemId(),
                        "GOODS",
                        null,
                        l.offerId(),
                        l.quantity().value()))
                .toList();
        TreeMap<Long, StockRow> rows = new TreeMap<>();
        Map<Long, BigDecimal> allocatable = new HashMap<>();
        if (wh != null) {
            for (Long offerId : lines.stream()
                    .map(SingleWarehouseSourcing.Line::offerId)
                    .distinct()
                    .sorted()
                    .toList()) {
                StockRow r = ledger.lock(offerId, wh.id);
                if (r != null && Objects.equals(r.sellerId, cmd.sellerId())) {
                    rows.put(offerId, r);
                    allocatable.put(offerId, r.levels().allocatable(false));
                }
            }
        }
        SingleWarehouseSourcing.Plan plan = SingleWarehouseSourcing.plan(lines, allocatable);
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        Map<Long, List<SingleWarehouseSourcing.Line>> perOffer = plan.allocated().stream()
                .collect(Collectors.groupingBy(
                        SingleWarehouseSourcing.Line::offerId, TreeMap::new, Collectors.toList()));
        for (Map.Entry<Long, List<SingleWarehouseSourcing.Line>> e : perOffer.entrySet()) {
            ledger.apply(
                    rows.get(e.getKey()),
                    StockBizType.RESHIP_DEDUCT,
                    cmd.aftersaleNo(),
                    e.getValue().stream()
                            .map(l -> new StockLedger.Part(l.itemId(), StockDelta.reshipDeduct(l.quantity())))
                            .toList(),
                    SYSTEM,
                    null,
                    misc.avgCost(e.getKey()));
        }
        String parent = allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", cmd.orderNo())
                        .eq("source_biz_no", "")
                        .last("LIMIT 1"))
                .stream()
                .map(a -> a.parentOrderNo)
                .findFirst()
                .orElse(cmd.orderNo());
        LocalDateTime now = ledger.now();
        cache.put(wh.id, wh);
        List<AllocationView> result = new ArrayList<>();
        for (ReshipLine l : cmd.lines()) {
            OrderAllocationRow a = new OrderAllocationRow();
            a.parentOrderNo = parent;
            a.orderNo = cmd.orderNo();
            a.itemId = l.itemId();
            a.itemType = "GOODS";
            a.sellerId = cmd.sellerId();
            a.offerId = l.offerId();
            a.productId = l.productId();
            a.warehouseId = wh.id;
            a.quantity = l.quantity().value();
            a.shippedQuantity = BigDecimal.ZERO;
            a.releasedQuantity = BigDecimal.ZERO;
            a.status = AllocationStatus.DEDUCTED.name();
            a.sourceBizNo = cmd.aftersaleNo();
            a.version = 0;
            a.createdAt = now;
            a.updatedAt = now;
            allocations.insert(a);
            result.add(view(a, cache));
        }
        return result;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public List<AllocationView> getAllocations(String orderNo) {
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        return allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", orderNo)
                        .orderByAsc("id"))
                .stream()
                .map(a -> view(a, cache))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LockedByUnpaidView> lockedByUnpaid(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return List.of();
        }
        return stocks.totalsByOffer(offerIds).stream()
                .map(t -> new LockedByUnpaidView(t.offerId, t.locked, t.available))
                .toList();
    }

    // ---------------------------------------------------------------- 内部

    private List<OrderAllocationRow> byParent(String parent) {
        return allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("parent_order_no", parent)
                .eq("source_biz_no", "")
                .orderByAsc("id"));
    }

    private StockRow requireRow(long offerId, long warehouseId) {
        StockRow row = ledger.lock(offerId, warehouseId);
        if (row == null) {
            throw new BizException(InventoryError.INV_STOCK_NOT_FOUND);
        }
        return row;
    }

    private void transition(
            OrderAllocationRow a,
            AllocationStatus from,
            AllocationStatus to,
            BigDecimal shipped,
            BigDecimal released,
            LocalDateTime now) {
        AllocationStatus.valueOf(a.status).require(from);
        if (allocations.transition(a.id, from.name(), a.version, to.name(), shipped, released, now) == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        a.status = to.name();
        a.shippedQuantity = shipped;
        a.releasedQuantity = released;
        a.version = a.version + 1;
    }

    private AllocationView view(OrderAllocationRow a, Map<Long, WarehouseRow> cache) {
        WarehouseRow w = warehouses.cached(cache, a.warehouseId);
        return new AllocationView(
                a.orderNo,
                a.itemId,
                a.itemType,
                a.offerId,
                new Quantity(a.quantity),
                w == null ? null : Warehouses.brief(w),
                a.status);
    }
}
