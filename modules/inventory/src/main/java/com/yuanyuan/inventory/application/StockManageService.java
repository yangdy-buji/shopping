package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.inventory.StockValueChanged;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.domain.AdjustmentStatus;
import com.yuanyuan.inventory.domain.AdjustmentType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.domain.WarehouseType;
import com.yuanyuan.inventory.infrastructure.StockAdjustmentItemMapper;
import com.yuanyuan.inventory.infrastructure.StockAdjustmentItemRow;
import com.yuanyuan.inventory.infrastructure.StockAdjustmentMapper;
import com.yuanyuan.inventory.infrastructure.StockAdjustmentRow;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockLogRow;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理后台库存：列表、调整单（提交 → 确认 / 取消）、安全库存、流水。 */
@Service
class StockManageService implements StockManageApi {

    /** 期初库存调整单的 requestId 前缀（每仓一张：OPENING:{仓 id}）。 */
    static final String OPENING_REQUEST_PREFIX = "OPENING:";

    private final StockLedger ledger;
    private final Warehouses warehouses;
    private final StockMapper stocks;
    private final StockLogMapper logs;
    private final StockAdjustmentMapper adjustments;
    private final StockAdjustmentItemMapper items;
    private final IdGenerator ids;
    private final StockValuation valuation;
    private final SupplierStockSync supplierSync;

    StockManageService(
            StockLedger ledger,
            Warehouses warehouses,
            StockMapper stocks,
            StockLogMapper logs,
            StockAdjustmentMapper adjustments,
            StockAdjustmentItemMapper items,
            IdGenerator ids,
            StockValuation valuation,
            SupplierStockSync supplierSync) {
        this.supplierSync = supplierSync;
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.stocks = stocks;
        this.logs = logs;
        this.adjustments = adjustments;
        this.items = items;
        this.ids = ids;
        this.valuation = valuation;
    }

    // ---------------------------------------------------------------- 列表

    @Override
    @Transactional(readOnly = true)
    public PageResult<StockRowView> listStock(StockListQuery q) {
        PageQuery page = q.page();
        BigDecimal defaultThreshold = ledger.defaultThreshold(q.sellerId());
        QueryWrapper<StockRow> w = new QueryWrapper<StockRow>()
                .eq("seller_id", q.sellerId())
                .eq("offer_deleted", false)
                .eq(q.warehouseId() != null, "warehouse_id", q.warehouseId());
        if (q.offerIds() != null) {
            if (q.offerIds().isEmpty()) {
                return PageResult.of(List.of(), 0, page);
            }
            w.in("offer_id", q.offerIds());
        }
        String keyword = q.keyword() == null ? "" : q.keyword().trim();
        if (!keyword.isEmpty()) {
            long id;
            try {
                id = Long.parseLong(keyword);
            } catch (NumberFormatException e) {
                // 按标题 / sellerSku 搜索由接口层经商品模块解析为 offerIds
                return PageResult.of(List.of(), 0, page);
            }
            w.and(x -> x.eq("offer_id", id).or().eq("product_id", id));
        }
        if (Boolean.TRUE.equals(q.lowStockOnly())) {
            w.apply(LowStockAlert.condition("stock", "{0}"), defaultThreshold);
        }
        long total = stocks.selectCount(w);
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        List<StockRowView> rows =
                stocks.selectList(w.orderByDesc("updated_at").orderByAsc("id").last(limit(page))).stream()
                        .map(r -> {
                            WarehouseRow wh = warehouses.cached(cache, r.warehouseId);
                            BigDecimal threshold = r.lowStockThreshold != null ? r.lowStockThreshold : defaultThreshold;
                            return new StockRowView(
                                    r.offerId,
                                    r.productId,
                                    r.warehouseId,
                                    wh == null ? null : wh.code,
                                    r.available,
                                    r.locked,
                                    r.committed,
                                    r.defective,
                                    r.safetyStock,
                                    threshold,
                                    r.levels().needsRestock(threshold),
                                    r.levels().inStock(),
                                    instant(r.updatedAt));
                        })
                        .toList();
        return PageResult.of(rows, total, page);
    }

    // ---------------------------------------------------------------- 调整单

    @Override
    @Transactional
    public String submitAdjustment(AdjustmentCommand cmd) {
        if (cmd.requestId() == null
                || cmd.requestId().isBlank()
                || cmd.requestId().length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.requestIdRequired"));
        }
        StockAdjustmentRow prior = adjustments.selectOne(new QueryWrapper<StockAdjustmentRow>()
                .eq("seller_id", cmd.sellerId())
                .eq("request_id", cmd.requestId()));
        if (prior != null) {
            return prior.adjustmentNo; // 幂等：同一 requestId 返回首次的调整单号
        }
        AdjustmentType type = AdjustmentType.parse(cmd.type());
        if (type == AdjustmentType.OPENING || cmd.requestId().startsWith(OPENING_REQUEST_PREFIX)) {
            // 期初库存只能经 recordOpeningBalance（每仓一次、当场确认）
            throw new BizException(
                    InventoryError.INV_QUANTITY_INVALID,
                    MessageText.variant(InventoryError.INV_QUANTITY_INVALID, "openingViaDedicatedEntry"));
        }
        return insertDraft(cmd, type);
    }

    private String insertDraft(AdjustmentCommand cmd, AdjustmentType type) {
        WarehouseRow wh = warehouses.ofSeller(cmd.sellerId(), cmd.warehouseId());
        if (WarehouseType.isSupplier(wh.type)) {
            // 供应商虚拟仓的数量只经 syncSupplierAvailable 写入（供应链 S1）：入库、调整、盘点、报损、处置与期初一律拒绝
            throw new BizException(InventoryError.INV_SUPPLIER_WAREHOUSE_MANUAL);
        }
        if (cmd.lines() == null || cmd.lines().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.linesRequired"));
        }
        Set<Long> seen = new HashSet<>();
        for (AdjustmentLine l : cmd.lines()) {
            if (!seen.add(l.offerId())) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.duplicateAdjustOffer"));
            }
            type.validate(l.quantity(), l.unitCost());
            if (sibling(cmd.sellerId(), l.offerId(), cmd.warehouseId()) == null) {
                throw new BizException(InventoryError.INV_STOCK_NOT_FOUND);
            }
        }
        LocalDateTime now = ledger.now();
        StockAdjustmentRow a = new StockAdjustmentRow();
        a.adjustmentNo = "ADJ" + ids.nextId();
        a.sellerId = cmd.sellerId();
        a.warehouseId = cmd.warehouseId();
        a.type = type.name();
        a.status = AdjustmentStatus.DRAFT.name();
        a.requestId = cmd.requestId();
        a.remark = cmd.remark();
        a.supplierName = cmd.supplierName();
        a.poRef = cmd.poRef();
        a.recoveryAmount = cmd.recoveryAmount();
        a.operatorId = cmd.operatorId();
        a.createdAt = now;
        a.updatedAt = now;
        adjustments.insert(a);
        for (AdjustmentLine l : cmd.lines()) {
            StockAdjustmentItemRow i = new StockAdjustmentItemRow();
            i.adjustmentNo = a.adjustmentNo;
            i.offerId = l.offerId();
            i.quantity = l.quantity();
            i.unitCost = type.isCostReceipt() ? l.unitCost() : null;
            items.insert(i);
        }
        return a.adjustmentNo;
    }

    @Override
    @Transactional
    public void confirmAdjustment(long sellerId, String adjustmentNo, long operatorId) {
        StockAdjustmentRow a = lockAdjustment(sellerId, adjustmentNo);
        if (AdjustmentStatus.CONFIRMED.name().equals(a.status)) {
            return; // 幂等
        }
        if (!AdjustmentStatus.DRAFT.name().equals(a.status)) {
            throw new BizException(InventoryError.INV_ADJUSTMENT_STATE);
        }
        AdjustmentType type = AdjustmentType.valueOf(a.type);
        List<StockAdjustmentItemRow> lines = itemsOf(adjustmentNo);
        lines.sort(Comparator.comparingLong(i -> i.offerId));
        String operator = "staff:" + operatorId;
        List<StockValueChanged.Line> values = new ArrayList<>();
        for (StockAdjustmentItemRow i : lines) {
            StockRow row = rowForAdjustment(a.sellerId, i.offerId, a.warehouseId);
            StockDelta delta = type.delta(row.levels(), i.quantity);
            if (!row.levels().apply(delta).isValid()) {
                throw new BizException(
                        InventoryError.INV_ADJUST_INSUFFICIENT,
                        MessageText.variant(InventoryError.INV_ADJUST_INSUFFICIENT, "offer", String.valueOf(i.offerId)),
                        Map.of("offerId", String.valueOf(i.offerId)));
            }
            BigDecimal logCost = valueLines(type, a, i, delta, values);
            i.beforeAvailable = row.available;
            ledger.apply(
                    row,
                    type.bizType(),
                    adjustmentNo,
                    List.of(new StockLedger.Part(i.offerId, delta)),
                    operator,
                    reason(type, a.remark),
                    logCost);
            i.afterAvailable = row.available;
            items.updateById(i);
        }
        LocalDateTime now = ledger.now();
        if (adjustments.finish(a.id, AdjustmentStatus.CONFIRMED.name(), now, now) == 0) {
            throw new BizException(InventoryError.INV_ADJUSTMENT_STATE);
        }
        valuation.publish(adjustmentNo, a.sellerId, type.name(), values);
    }

    /**
     * 一行调整的计价（永续盘存，切片 D2，变更 iteration-4 #403–#405），在数量变更之前调用：
     * <ul>
     *   <li>INBOUND / OPENING：按单价重算移动加权（{@link StockValuation#receive}），价值 = 数量 × 单价（PURCHASE / OPENING）；
     *       第一次定价时已在库的无成本数量一并按该单价计价（COST_ADOPTION）
     *   <li>ADJUST / STOCKTAKE：可售增量 × 当前均价（COUNT，盘盈为正、盘亏为负）
     *   <li>DAMAGE：可售转残次，− 数量 × 当前均价（残次按零账面）
     *   <li>残次处置：不计价（残次已是零账面），流水仍按均价记 unit_cost 备查
     * </ul>
     * 没有成本记录的 offer 不计价（账面与“在库数量 × 均价”同为 0）。
     *
     * @return 流水 unit_cost（收货为单价，其余为当前均价）
     */
    private BigDecimal valueLines(
            AdjustmentType type,
            StockAdjustmentRow a,
            StockAdjustmentItemRow i,
            StockDelta delta,
            List<StockValueChanged.Line> values) {
        if (type.isCostReceipt()) {
            if (type == AdjustmentType.OPENING && items.countOtherConfirmedOpening(i.offerId, a.adjustmentNo) == 0) {
                // 期初第一次出现的 offer：已在库但从未入账的数量（D2 之前的 INBOUND 有成本行却没有凭证）按当前均价一并计入期初；
                // 没有成本行的由 receive 按本行单价补记
                BigDecimal avg = valuation.average(i.offerId);
                if (avg != null) {
                    values.add(StockValuation.line(
                            i.offerId, a.warehouseId, StockValueChanged.COST_ADOPTION, stocks.onHand(i.offerId), avg));
                }
            }
            BigDecimal adopted = valuation.receive(i.offerId, a.sellerId, i.quantity, i.unitCost);
            String reason = type == AdjustmentType.OPENING ? StockValueChanged.OPENING : StockValueChanged.PURCHASE;
            values.add(StockValuation.line(i.offerId, a.warehouseId, reason, i.quantity, i.unitCost));
            values.add(StockValuation.line(
                    i.offerId, a.warehouseId, StockValueChanged.COST_ADOPTION, adopted, i.unitCost));
            return i.unitCost;
        }
        BigDecimal avg = valuation.average(i.offerId);
        switch (type) {
            case ADJUST, STOCKTAKE ->
                values.add(
                        StockValuation.line(i.offerId, a.warehouseId, StockValueChanged.COUNT, delta.available(), avg));
            case DAMAGE ->
                values.add(StockValuation.line(
                        i.offerId, a.warehouseId, StockValueChanged.DAMAGE, delta.available(), avg));
            default -> {
                // 残次处置：零账面，不计价
            }
        }
        return avg;
    }

    // ---------------------------------------------------------------- 期初库存

    @Override
    @Transactional
    public String recordOpeningBalance(OpeningBalanceCommand cmd) {
        String requestId = OPENING_REQUEST_PREFIX + cmd.warehouseId();
        StockAdjustmentRow prior = adjustments.selectOne(new QueryWrapper<StockAdjustmentRow>()
                .eq("seller_id", cmd.sellerId())
                .eq("request_id", requestId));
        if (prior != null) {
            throw new BizException(
                    InventoryError.INV_ADJUSTMENT_STATE,
                    MessageText.variant(
                            InventoryError.INV_ADJUSTMENT_STATE, "openingAlreadyRecorded", prior.adjustmentNo),
                    Map.of("adjustmentNo", prior.adjustmentNo));
        }
        String no = insertDraft(
                new AdjustmentCommand(
                        requestId,
                        cmd.sellerId(),
                        cmd.warehouseId(),
                        AdjustmentType.OPENING.name(),
                        cmd.lines(),
                        cmd.remark(),
                        null,
                        null,
                        null,
                        cmd.operatorId()),
                AdjustmentType.OPENING);
        confirmAdjustment(cmd.sellerId(), no, cmd.operatorId());
        return no;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdjustmentView> listOpeningBalances(long sellerId) {
        List<StockAdjustmentRow> rows = adjustments.selectList(new QueryWrapper<StockAdjustmentRow>()
                .eq("seller_id", sellerId)
                .eq("type", AdjustmentType.OPENING.name())
                .orderByAsc("warehouse_id"));
        return views(rows);
    }

    @Override
    @Transactional
    public void cancelAdjustment(long sellerId, String adjustmentNo, long operatorId) {
        StockAdjustmentRow a = lockAdjustment(sellerId, adjustmentNo);
        if (AdjustmentStatus.CANCELLED.name().equals(a.status)) {
            return;
        }
        if (!AdjustmentStatus.DRAFT.name().equals(a.status)
                || adjustments.finish(a.id, AdjustmentStatus.CANCELLED.name(), null, ledger.now()) == 0) {
            throw new BizException(InventoryError.INV_ADJUSTMENT_STATE);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AdjustmentView> listAdjustments(AdjustmentQuery q) {
        QueryWrapper<StockAdjustmentRow> w = new QueryWrapper<StockAdjustmentRow>()
                .eq("seller_id", q.sellerId())
                .eq(q.status() != null && !q.status().isBlank(), "status", q.status());
        long total = adjustments.selectCount(w);
        List<StockAdjustmentRow> rows =
                adjustments.selectList(w.orderByDesc("id").last(limit(q.page())));
        return PageResult.of(views(rows), total, q.page());
    }

    private List<AdjustmentView> views(List<StockAdjustmentRow> rows) {
        Map<String, List<StockAdjustmentItemRow>> byNo = rows.isEmpty()
                ? Map.of()
                : items
                        .selectList(new QueryWrapper<StockAdjustmentItemRow>()
                                .in(
                                        "adjustment_no",
                                        rows.stream().map(r -> r.adjustmentNo).toList())
                                .orderByAsc("offer_id"))
                        .stream()
                        .collect(Collectors.groupingBy(i -> i.adjustmentNo));
        List<AdjustmentView> views = rows.stream()
                .map(r -> new AdjustmentView(
                        r.adjustmentNo,
                        r.warehouseId,
                        r.type,
                        r.status,
                        r.remark,
                        r.supplierName,
                        r.poRef,
                        r.recoveryAmount,
                        r.operatorId,
                        instant(r.createdAt),
                        instant(r.confirmedAt),
                        byNo.getOrDefault(r.adjustmentNo, List.of()).stream()
                                .map(i -> new AdjustmentItemView(
                                        i.offerId, i.quantity, i.unitCost, i.beforeAvailable, i.afterAvailable))
                                .toList()))
                .toList();
        return views;
    }

    private StockAdjustmentRow lockAdjustment(long sellerId, String adjustmentNo) {
        StockAdjustmentRow a = adjustments.lockByNo(sellerId, adjustmentNo);
        if (a == null) {
            throw new BizException(InventoryError.INV_ADJUSTMENT_NOT_FOUND);
        }
        return a;
    }

    private List<StockAdjustmentItemRow> itemsOf(String adjustmentNo) {
        return new ArrayList<>(
                items.selectList(new QueryWrapper<StockAdjustmentItemRow>().eq("adjustment_no", adjustmentNo)));
    }

    private static String reason(AdjustmentType type, String remark) {
        String r = remark == null || remark.isBlank() ? type.name() : type.name() + ": " + remark;
        return r.length() <= 255 ? r : r.substring(0, 255);
    }

    // ---------------------------------------------------------------- 供应商虚拟仓（供应链 S1）

    @Override
    @Transactional
    public SupplierSyncResult syncSupplierAvailable(SyncSupplierStockCommand cmd) {
        return supplierSync.sync(cmd);
    }

    // ---------------------------------------------------------------- 安全库存、流水

    @Override
    @Transactional
    public void setSafetyStock(SetSafetyStockCommand cmd) {
        if (cmd.safetyStock() == null
                || cmd.safetyStock().signum() < 0
                || !AdjustmentType.isWhole(cmd.safetyStock())
                || (cmd.lowStockThreshold() != null && cmd.lowStockThreshold().signum() < 0)) {
            throw new BizException(InventoryError.INV_QUANTITY_INVALID);
        }
        StockRow row = ledger.lock(cmd.offerId(), cmd.warehouseId());
        if (row == null || row.sellerId != cmd.sellerId()) {
            throw new BizException(InventoryError.INV_STOCK_NOT_FOUND);
        }
        ledger.setSafety(row, cmd.safetyStock(), cmd.lowStockThreshold());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<StockLogView> listLogs(StockLogQuery q) {
        QueryWrapper<StockLogRow> w = new QueryWrapper<StockLogRow>()
                .eq("seller_id", q.sellerId())
                .eq(q.offerId() != null, "offer_id", q.offerId())
                .eq(q.warehouseId() != null, "warehouse_id", q.warehouseId())
                .eq(q.bizNo() != null && !q.bizNo().isBlank(), "biz_no", q.bizNo())
                .ge(q.from() != null, "created_at", q.from() == null ? null : utc(q.from()))
                .lt(q.to() != null, "created_at", q.to() == null ? null : utc(q.to()));
        long total = logs.selectCount(w);
        List<StockLogView> views = logs.selectList(w.orderByDesc("id").last(limit(q.page()))).stream()
                .map(l -> new StockLogView(
                        l.id,
                        l.offerId,
                        l.warehouseId,
                        l.bizType,
                        l.bizNo,
                        l.itemId,
                        l.deltaAvailable,
                        l.deltaLocked,
                        l.deltaCommitted,
                        l.deltaDefective,
                        l.afterAvailable,
                        l.afterLocked,
                        l.afterCommitted,
                        l.afterDefective,
                        l.reason,
                        l.operator,
                        instant(l.createdAt)))
                .toList();
        return PageResult.of(views, total, q.page());
    }

    private static String limit(PageQuery page) {
        return "LIMIT " + page.size() + " OFFSET " + page.offset();
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    /**
     * 本仓的库存行；本仓没有时取该商家同一 offer 在其他仓的行（多仓：在新仓首次入库时据此建行，变更 #42）。都没有返回 null
     * （服务类、待审核未绑定产品或不属于本商家的 offer）。
     */
    private StockRow sibling(long sellerId, long offerId, long warehouseId) {
        List<StockRow> rows = stocks.selectList(new QueryWrapper<StockRow>()
                .eq("offer_id", offerId)
                .eq("seller_id", sellerId)
                .orderByAsc("id"));
        return rows.stream()
                .filter(r -> r.warehouseId == warehouseId)
                .findFirst()
                .orElse(rows.isEmpty() ? null : rows.getFirst());
    }

    /**
     * 确认调整单时取本仓库存行并加锁；本仓没有而其他仓有时先建 0 库存行（INSERT … ON DUPLICATE KEY 再加锁，
     * 不对不存在的行先 SELECT … FOR UPDATE，避免间隙锁死锁）。
     */
    private StockRow rowForAdjustment(long sellerId, long offerId, long warehouseId) {
        StockRow ref = sibling(sellerId, offerId, warehouseId);
        if (ref == null) {
            throw new BizException(InventoryError.INV_STOCK_NOT_FOUND);
        }
        if (ref.warehouseId == warehouseId) {
            return ledger.lock(offerId, warehouseId);
        }
        StockLedger.Created c = ledger.createZeroRow(sellerId, offerId, ref.productId, warehouseId);
        if (c.created()) {
            ledger.apply(
                    c.row(),
                    com.yuanyuan.inventory.domain.StockBizType.INIT,
                    String.valueOf(offerId),
                    List.of(new StockLedger.Part(offerId, StockDelta.ZERO)),
                    StockOrderService.SYSTEM,
                    "FIRST_ADJUSTMENT",
                    null);
        }
        return c.row();
    }
}
