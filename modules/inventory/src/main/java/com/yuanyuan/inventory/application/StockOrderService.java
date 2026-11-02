package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.inventory.AllocationReallocated;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * StockApi 实现。所有写方法与调用方同一事务（REQUIRED）；幂等先查（分配、流水、墓碑），唯一键只做最后防线，
 * 不在方法内吞掉唯一键冲突（异常穿过事务代理会把调用方事务标记为只回滚）。
 * 选仓（sourceAndLock、previewSourcing、deductForReship）走 {@link SourcingEngine} 的规则链；只有一个候选仓时即迭代 1 的单仓行为。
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
    private final SourcingMapper sourcing;
    private final SourcingEngine engine;
    private final PreviewCache previewCache;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    StockOrderService(
            StockLedger ledger,
            Warehouses warehouses,
            StockMapper stocks,
            StockLogMapper logs,
            OrderAllocationMapper allocations,
            InventoryMiscMapper misc,
            SourcingMapper sourcing,
            SourcingEngine engine,
            PreviewCache previewCache,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.stocks = stocks;
        this.logs = logs;
        this.allocations = allocations;
        this.misc = misc;
        this.sourcing = sourcing;
        this.engine = engine;
        this.previewCache = previewCache;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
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
        List<RuleChainSourcing.Line> lines = cmd.lines().stream()
                .map(l -> new RuleChainSourcing.Line(
                        l.orderNo(),
                        l.itemId(),
                        "GIFT".equals(l.itemType()),
                        l.parentItemId(),
                        l.offerId(),
                        l.quantity().value(),
                        l.lineAmount() == null ? null : l.lineAmount().amount(),
                        l.requiredCapabilities(),
                        l.requiredServiceCoverage() == null
                                ? null
                                : l.requiredServiceCoverage().serviceType()))
                .toList();
        ShipToDto to = cmd.shipTo();
        SourcingEngine.Outcome out = engine.run(new SourcingEngine.Input(
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                to == null ? null : to.state(),
                lines,
                true,
                null));
        RuleChainSourcing.Plan plan = out.plan();
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        boolean lowStock = lockRows(out, plan.allocations(), StockBizType.LOCK, parent, SYSTEM, null);
        Map<Long, LockLine> byItem = cmd.lines().stream()
                .collect(Collectors.toMap(LockLine::itemId, l -> l, (a, b) -> a, LinkedHashMap::new));
        LocalDateTime now = ledger.now();
        List<OrderAllocationRow> created = new ArrayList<>();
        for (RuleChainSourcing.Allocation al : plan.allocations()) {
            RuleChainSourcing.Line l = al.line();
            OrderAllocationRow a = newAllocation(
                    parent,
                    l.orderNo(),
                    l.itemId(),
                    l.gift() ? "GIFT" : "GOODS",
                    l.parentItemId(),
                    cmd.sellerId(),
                    l.offerId(),
                    byItem.get(l.itemId()).productId(),
                    al.warehouseId(),
                    l.quantity(),
                    AllocationStatus.LOCKED,
                    "",
                    now);
            allocations.insert(a);
            created.add(a);
        }
        List<ShortageLine> giftShortages =
                plan.giftShortages().stream().map(StockOrderService::shortage).toList();
        ObjectNode result = resultJson("ORDER", created, giftShortages, lowStock, plan.split(), plan.fallbackUsed());
        writeLog(parent, cmd.sellerId(), to == null ? null : to.postalCode(), out, plan, result, now);
        Map<Long, WarehouseRow> cache = new HashMap<>(out.warehouses());
        return new SourceAndLockResult(
                parent,
                created.stream().map(a -> view(a, cache)).toList(),
                plan.split(),
                lowStock,
                plan.onlyGiftShort(),
                giftShortages);
    }

    /**
     * 按 (offer, 仓) 升序汇总条件更新、流水按行记；返回锁后是否有行低于低库存阈值。行已由选仓加锁。
     */
    private boolean lockRows(
            SourcingEngine.Outcome out,
            List<RuleChainSourcing.Allocation> planned,
            StockBizType type,
            String bizNo,
            String operator,
            BigDecimal unitCostOrNull) {
        Map<StockKey, List<RuleChainSourcing.Allocation>> groups =
                byStockRow(planned, a -> a.line().offerId(), RuleChainSourcing.Allocation::warehouseId);
        boolean lowStock = false;
        for (List<RuleChainSourcing.Allocation> g : groups.values()) {
            StockRow row = out.row(g.getFirst().line().offerId(), g.getFirst().warehouseId());
            ledger.apply(
                    row,
                    type,
                    bizNo,
                    g.stream()
                            .map(a -> new StockLedger.Part(
                                    a.line().itemId(),
                                    type == StockBizType.LOCK
                                            ? StockDelta.lock(a.line().quantity())
                                            : StockDelta.reshipDeduct(a.line().quantity())))
                            .toList(),
                    operator,
                    null,
                    type == StockBizType.RESHIP_DEDUCT ? misc.avgCost(row.offerId) : unitCostOrNull);
            lowStock |= row.levels().isLow(ledger.threshold(row));
        }
        return lowStock;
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
        boolean split = existing.stream().map(a -> a.warehouseId).distinct().count() > 1;
        String stored = misc.lastSourcingResult(parent);
        if (stored != null) {
            JsonNode n = JSON.readTree(stored);
            lowStock = n.path("lowStock").asBoolean(false);
            split = n.path("split").asBoolean(split);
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
                parent, existing.stream().map(a -> view(a, cache)).toList(), split, lowStock, !gifts.isEmpty(), gifts);
    }

    private static ObjectNode resultJson(
            String type,
            List<OrderAllocationRow> created,
            List<ShortageLine> gifts,
            boolean lowStock,
            boolean split,
            boolean fallbackUsed) {
        ObjectNode result = JSON.createObjectNode();
        result.put("type", type);
        ArrayNode allocs = result.putArray("allocations");
        for (OrderAllocationRow a : created) {
            allocs.addObject()
                    .put("orderNo", a.orderNo)
                    .put("itemId", String.valueOf(a.itemId))
                    .put("itemType", a.itemType)
                    .put("offerId", String.valueOf(a.offerId))
                    .put("warehouseId", String.valueOf(a.warehouseId))
                    .put("quantity", SourcingEngine.plain(a.quantity));
        }
        ArrayNode giftArr = result.putArray("giftShortages");
        for (ShortageLine g : gifts) {
            giftArr.addObject()
                    .put("itemId", String.valueOf(g.itemId()))
                    .put("itemType", g.itemType())
                    .put("offerId", String.valueOf(g.offerId()))
                    .put("requested", g.requested().toString())
                    .put("allocatable", SourcingEngine.plain(g.allocatable()));
        }
        result.put("lowStock", lowStock);
        result.put("split", split);
        result.put("fallbackUsed", fallbackUsed);
        return result;
    }

    /** 选仓日志：只记真实选仓（sourceAndLock、补发、改派），预演不记。 */
    private void writeLog(
            String bizNo,
            long sellerId,
            String zip,
            SourcingEngine.Outcome out,
            RuleChainSourcing.Plan plan,
            ObjectNode result,
            LocalDateTime now) {
        ArrayNode trace = JSON.createArrayNode();
        if (plan != null) {
            for (RuleChainSourcing.Decision d : plan.trace()) {
                ObjectNode t = trace.addObject().put("ruleCode", d.ruleCode()).put("reason", d.reason());
                ArrayNode kept = t.putArray("keptWarehouseIds");
                d.keptWarehouseIds().forEach(id -> kept.add(String.valueOf(id)));
            }
        }
        String state = out == null || out.shipToState() == null ? "" : out.shipToState();
        sourcing.insertLog(
                ids.nextId(),
                bizNo,
                sellerId,
                zip == null ? "" : truncate(zip, 10),
                truncate(state, 2),
                JSON.writeValueAsString(out == null ? List.of() : out.candidates()),
                JSON.writeValueAsString(out == null ? List.of() : out.excluded()),
                trace.toString(),
                result.toString(),
                result.path("split").asBoolean(false),
                result.path("fallbackUsed").asBoolean(false),
                now);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static ShortageLine shortage(RuleChainSourcing.Shortage s) {
        return new ShortageLine(
                s.line().itemId(),
                s.line().gift() ? "GIFT" : "GOODS",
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
        query.lines().forEach(p -> requireWholePositive(p.quantity()));
        String key = PreviewCache.key(query);
        PreviewSourcingResult cached = previewCache.get(key);
        if (cached != null) {
            return cached;
        }
        SourcingEngine.Outcome out = preview(query.sellerId(), query.shipToZip(), query.lines(), null);
        PreviewSourcingResult result = previewResult(query.lines(), out);
        previewCache.put(key, result);
        return result;
    }

    /** 预演 / 模拟共用：行号即 itemId，赠品的主商品行为同 offer 的第一个非赠品行。 */
    SourcingEngine.Outcome preview(
            long sellerId, String zip, List<PreviewLine> previewLines, List<RuleChainSourcing.RuleConfig> rules) {
        List<RuleChainSourcing.Line> lines = new ArrayList<>();
        for (int i = 0; i < previewLines.size(); i++) {
            PreviewLine p = previewLines.get(i);
            Long parentItem = null;
            if (p.parentOfferId() != null) {
                for (int j = 0; j < previewLines.size(); j++) {
                    PreviewLine q = previewLines.get(j);
                    if (q.parentOfferId() == null && q.offerId() == p.parentOfferId()) {
                        parentItem = (long) j;
                        break;
                    }
                }
            }
            lines.add(new RuleChainSourcing.Line(
                    null,
                    i,
                    p.parentOfferId() != null,
                    parentItem,
                    p.offerId(),
                    p.quantity().value(),
                    null,
                    null,
                    null));
        }
        return engine.run(new SourcingEngine.Input(sellerId, zip, null, lines, false, rules));
    }

    PreviewSourcingResult previewResult(List<PreviewLine> previewLines, SourcingEngine.Outcome out) {
        RuleChainSourcing.Plan plan = out.plan();
        Map<Long, Long> whByItem = new HashMap<>();
        plan.allocations().forEach(a -> whByItem.put(a.line().itemId(), a.warehouseId()));
        List<PreviewAllocation> result = new ArrayList<>();
        boolean lowStock = false;
        for (int i = 0; i < previewLines.size(); i++) {
            Long wh = whByItem.get((long) i);
            result.add(new PreviewAllocation(previewLines.get(i).offerId(), wh, wh != null));
        }
        List<WarehouseBrief> briefs = new ArrayList<>();
        for (Long wh : plan.warehouseIds()) {
            briefs.add(Warehouses.brief(out.warehouses().get(wh)));
        }
        for (RuleChainSourcing.Allocation a : plan.allocations()) {
            StockRow r = out.row(a.line().offerId(), a.warehouseId());
            if (r != null && r.levels().isLow(ledger.threshold(r))) {
                lowStock = true;
            }
        }
        return new PreviewSourcingResult(result, briefs, plan.fulfilled(), plan.split(), lowStock);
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

    /** LOCKED 分配释放回可售：按 (offer, 仓) 升序加锁与条件更新，流水按行记；数量取未改派走的部分。 */
    private void release(List<OrderAllocationRow> targets, StockBizType type, String bizNo, String reason) {
        Map<StockKey, List<OrderAllocationRow>> groups = byStockRow(targets, a -> a.offerId, a -> a.warehouseId);
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g : groups.values()) {
            StockRow row = requireRow(g.getFirst().offerId, g.getFirst().warehouseId);
            ledger.apply(
                    row,
                    type,
                    bizNo,
                    g.stream()
                            .map(a -> new StockLedger.Part(a.itemId, StockDelta.unlock(a.remainingCommitted())))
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
            if (all.stream()
                    .allMatch(a -> AllocationStatus.RELEASED.name().equals(a.status)
                            || AllocationStatus.REALLOCATED.name().equals(a.status))) {
                // 关单释放后迟到的支付：不再扣减，由支付自动退款
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            return; // 已扣减：幂等
        }
        Map<StockKey, List<OrderAllocationRow>> groups = byStockRow(locked, a -> a.offerId, a -> a.warehouseId);
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g : groups.values()) {
            StockRow row = requireRow(g.getFirst().offerId, g.getFirst().warehouseId);
            ledger.apply(
                    row,
                    StockBizType.DEDUCT,
                    cmd.orderNo(),
                    g.stream()
                            .map(a -> new StockLedger.Part(a.itemId, StockDelta.deduct(a.remainingCommitted())))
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
            StockRow row = requireRow(open.getFirst().offerId, line.warehouseId());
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

    /**
     * 拒付败诉取消子单：释放全部已扣减未出库的数量（committed → available，流水 RESTORE / DISPUTE_LOST）。
     * 按 (offer, 仓) 升序加锁，与预占、扣减、出库同一顺序，避免与并发的库存操作死锁；同一 (item, 仓) 的多条分配
     * （原单与补发）汇总成一条流水——流水唯一键是 (RESTORE, bizNo, itemId, warehouseId)，逐条写会让第二条被幂等检查跳过、
     * committed 永远不释放（全面 review 缺陷）。
     */
    @Override
    @Transactional
    public BigDecimal releaseUnshipped(String bizNo, String orderNo) {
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
                byStockRow(open, a -> a.offerId, a -> a.warehouseId).values()) {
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
                    SYSTEM,
                    "DISPUTE_LOST",
                    null);
            for (OrderAllocationRow a : g) {
                BigDecimal qty = a.remainingCommitted();
                AllocationStatus to =
                        a.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.RELEASED;
                transition(a, AllocationStatus.DEDUCTED, to, a.shippedQuantity, a.releasedQuantity.add(qty), now);
                total = total.add(qty);
            }
        }
        return total;
    }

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
        OrderAllocationRow ref = all.getFirst();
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
                null));
        RuleChainSourcing.Plan plan = out.plan();
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        lockRows(out, plan.allocations(), StockBizType.RESHIP_DEDUCT, cmd.aftersaleNo(), SYSTEM, null);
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
        cache.putAll(out.warehouses());
        Map<Long, ReshipLine> byItem = new HashMap<>();
        cmd.lines().forEach(l -> byItem.put(l.itemId(), l));
        List<OrderAllocationRow> created = new ArrayList<>();
        for (RuleChainSourcing.Allocation al : plan.allocations()) {
            ReshipLine l = byItem.get(al.line().itemId());
            OrderAllocationRow a = newAllocation(
                    parent,
                    cmd.orderNo(),
                    l.itemId(),
                    "GOODS",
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
        writeLog(
                cmd.aftersaleNo(),
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                out,
                plan,
                resultJson("RESHIP", created, List.of(), false, plan.split(), plan.fallbackUsed()),
                now);
        return created.stream().map(a -> view(a, cache)).toList();
    }

    // ---------------------------------------------------------------- 改派

    @Override
    @Transactional
    public AllocationView reallocate(ReallocateCommand cmd) {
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
        if (logs.exists(StockBizType.REALLOCATE_IN.name(), cmd.requestId(), cmd.itemId(), cmd.toWarehouseId()) > 0) {
            return rows.stream() // 幂等：同一 requestId 已改派
                    .filter(a -> a.warehouseId == cmd.toWarehouseId())
                    .findFirst()
                    .map(a -> view(a, cache))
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
        if (!"ACTIVE".equals(target.status)) {
            throw new BizException(InventoryError.INV_ALLOCATION_STATE, "The target warehouse is not active.");
        }
        BigDecimal open = source.remainingCommitted();
        BigDecimal qty = open;
        if (cmd.quantity() != null) {
            requireWholePositive(cmd.quantity());
            qty = cmd.quantity().value();
        }
        if (qty.compareTo(open) > 0) {
            throw new BizException(InventoryError.INV_QUANTITY_INVALID);
        }
        boolean deducted = AllocationStatus.DEDUCTED.name().equals(source.status);
        // 两行按仓库 id 升序加锁（同一 offer），与选仓的 (offer_id, warehouse_id) 顺序一致
        StockRow fromRow = null;
        StockRow toRow = null;
        for (long wh : new long[] {Math.min(source.warehouseId, target.id), Math.max(source.warehouseId, target.id)}) {
            if (wh == source.warehouseId) {
                fromRow = requireRow(source.offerId, wh);
            } else {
                toRow = ledger.lock(source.offerId, wh);
            }
        }
        BigDecimal targetAllocatable =
                toRow == null ? BigDecimal.ZERO : toRow.levels().allocatable(false);
        if (toRow == null || targetAllocatable.compareTo(qty) < 0) {
            throw new StockShortageException(List.of(new ShortageLine(
                    source.itemId, source.itemType, source.offerId, new Quantity(qty), targetAllocatable)));
        }
        String operator = "staff:" + cmd.operatorId();
        String reason = cmd.reason() == null ? null : truncate(cmd.reason(), 255);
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
        LocalDateTime now = ledger.now();
        AllocationStatus from = AllocationStatus.valueOf(source.status);
        BigDecimal released = source.releasedQuantity.add(qty);
        boolean rest = source.quantity
                        .subtract(source.shippedQuantity)
                        .subtract(released)
                        .signum()
                > 0;
        AllocationStatus after = rest
                ? from
                : source.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.REALLOCATED;
        transition(source, from, after, source.shippedQuantity, released, now);

        OrderAllocationRow dest = rows.stream()
                .filter(a -> a.warehouseId.longValue() == target.id.longValue())
                .findFirst()
                .orElse(null);
        if (dest == null) {
            dest = newAllocation(
                    source.parentOrderNo,
                    source.orderNo,
                    source.itemId,
                    source.itemType,
                    source.parentItemId,
                    source.sellerId,
                    source.offerId,
                    source.productId,
                    target.id,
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
        ObjectNode result = JSON.createObjectNode();
        result.put("type", "REALLOCATE");
        result.put("orderNo", source.orderNo);
        result.put("itemId", String.valueOf(source.itemId));
        result.put("offerId", String.valueOf(source.offerId));
        result.put("fromWarehouseId", String.valueOf(source.warehouseId));
        result.put("toWarehouseId", String.valueOf(target.id));
        result.put("quantity", SourcingEngine.plain(qty));
        result.put("status", from.name());
        result.put("split", false);
        result.put("fallbackUsed", false);
        ArrayNode trace = JSON.createArrayNode();
        trace.addObject()
                .put("ruleCode", "MANUAL_REALLOCATE")
                .put("reason", reason == null ? "operator reallocation" : reason)
                .putArray("keptWarehouseIds")
                .add(String.valueOf(target.id));
        sourcing.insertLog(
                ids.nextId(),
                cmd.requestId(),
                source.sellerId,
                "",
                "",
                "[]",
                "[]",
                trace.toString(),
                result.toString(),
                false,
                false,
                now);
        events.publishEvent(new AllocationReallocated(
                DomainEvent.newEventId(),
                source.orderNo,
                clock.instant(),
                source.orderNo,
                source.itemId,
                source.warehouseId,
                target.id,
                qty));
        cache.put(target.id, target);
        return view(dest, cache);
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

    private static OrderAllocationRow newAllocation(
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
            List<T> rows, java.util.function.ToLongFunction<T> offer, java.util.function.ToLongFunction<T> warehouse) {
        return rows.stream()
                .collect(Collectors.groupingBy(
                        r -> new StockKey(offer.applyAsLong(r), warehouse.applyAsLong(r)),
                        TreeMap::new,
                        Collectors.toList()));
    }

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
                new Quantity(AllocationStatus.LOCKED.name().equals(a.status) ? a.remainingCommitted() : a.quantity),
                w == null ? null : Warehouses.brief(w),
                a.status);
    }
}
