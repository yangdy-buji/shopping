package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.inventory.StockLow;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.domain.StockLevels;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockLogRow;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 库存变更的唯一路径：条件更新 stock → 按行写 stock_log（变动量与结果量）→ 维护 in_stock 冗余 →
 * offer 级“有货 ⇄ 无货”切换时发 StockChanged、进入低库存时发 StockLow。必须在调用方事务内、且行已用 {@link #lock} 加锁。
 */
@Component
class StockLedger {

    static final BigDecimal FALLBACK_LOW_THRESHOLD = BigDecimal.TEN;

    /** 一条流水对应的行与增量；同一 offer + 仓的多个订单行汇总成一次条件更新，流水仍按行记。 */
    record Part(long itemId, StockDelta delta) {}

    private final StockMapper stocks;
    private final StockLogMapper logs;
    private final InventoryMiscMapper misc;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    StockLedger(
            StockMapper stocks,
            StockLogMapper logs,
            InventoryMiscMapper misc,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.stocks = stocks;
        this.logs = logs;
        this.misc = misc;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    /** 加行锁读取（SELECT … FOR UPDATE）；没有库存行返回 null。多行时调用方按 (offer_id, warehouse_id) 升序调用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    StockRow lock(long offerId, long warehouseId) {
        return stocks.lockRow(offerId, warehouseId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void apply(
            StockRow row,
            StockBizType type,
            String bizNo,
            List<Part> parts,
            String operator,
            String reason,
            BigDecimal unitCost) {
        StockLevels before = row.levels();
        StockDelta total = parts.stream().map(Part::delta).reduce(StockDelta.ZERO, StockDelta::plus);
        StockLevels after = before.apply(total);
        if (!after.isValid()) {
            throw new BizException(InventoryError.INV_ADJUST_INSUFFICIENT);
        }
        boolean wasIn = Boolean.TRUE.equals(row.inStock);
        boolean nowIn = after.inStock();
        LocalDateTime now = now();
        int n = stocks.applyDelta(
                row.id,
                row.version,
                total.available(),
                total.locked(),
                total.committed(),
                total.defective(),
                nowIn,
                now);
        if (n == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        StockLevels running = before;
        for (Part p : parts) {
            running = running.apply(p.delta());
            logs.insert(log(row, type, bizNo, p, running, operator, reason, unitCost, now));
        }
        row.set(after);
        row.version = row.version + 1;
        row.inStock = nowIn;
        row.updatedAt = now;
        publishTransitions(row, before, after, wasIn, nowIn);
    }

    /** 设置安全库存与低库存阈值（乐观锁）；安全库存变化也可能切换“有货 ⇄ 无货”。 */
    @Transactional(propagation = Propagation.MANDATORY)
    void setSafety(StockRow row, BigDecimal safety, BigDecimal threshold) {
        StockLevels before = row.levels();
        StockLevels after = before.withSafetyStock(safety);
        boolean wasIn = Boolean.TRUE.equals(row.inStock);
        boolean nowIn = after.inStock();
        LocalDateTime now = now();
        if (stocks.updateSafety(row.id, row.version, safety, threshold, nowIn, now) == 0) {
            throw new BizException(InventoryError.INV_CONCURRENT_UPDATE);
        }
        row.set(after);
        row.lowStockThreshold = threshold;
        row.version = row.version + 1;
        row.inStock = nowIn;
        publishTransitions(row, before, after, wasIn, nowIn);
    }

    /** 建 0 库存行（幂等，不发事件）；返回该行（已加锁）与是否本次新建。 */
    @Transactional(propagation = Propagation.MANDATORY)
    Created createZeroRow(long sellerId, long offerId, long productId, long warehouseId) {
        long id = ids.nextId();
        stocks.insertZeroIfAbsent(id, sellerId, offerId, productId, warehouseId, now());
        StockRow row = stocks.lockRow(offerId, warehouseId);
        return new Created(row, row.id == id);
    }

    record Created(StockRow row, boolean created) {}

    /** 生效的低库存阈值：行上为空取商家默认值（sourcing_setting），都没有取 10。 */
    BigDecimal threshold(StockRow row) {
        if (row.lowStockThreshold != null) {
            return row.lowStockThreshold;
        }
        return defaultThreshold(row.sellerId);
    }

    BigDecimal defaultThreshold(long sellerId) {
        BigDecimal d = misc.defaultLowStockThreshold(sellerId);
        return d == null ? FALLBACK_LOW_THRESHOLD : d;
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private void publishTransitions(StockRow row, StockLevels before, StockLevels after, boolean wasIn, boolean nowIn) {
        // 非启用仓的数量变化不影响 offer 级有货（仓库启停用时由 WarehouseAdminService 重算）
        if (wasIn != nowIn
                && stocks.warehouseActive(row.warehouseId) > 0
                && stocks.countOtherInStock(row.offerId, row.id) == 0) {
            events.publishEvent(new StockChanged(
                    DomainEvent.newEventId(),
                    String.valueOf(row.offerId),
                    clock.instant(),
                    row.offerId,
                    row.productId,
                    row.sellerId,
                    nowIn,
                    BizCoded.NONE));
        }
        BigDecimal threshold = threshold(row);
        if (!before.isLow(threshold) && after.isLow(threshold)) {
            events.publishEvent(new StockLow(
                    DomainEvent.newEventId(),
                    String.valueOf(row.offerId),
                    clock.instant(),
                    row.offerId,
                    row.warehouseId,
                    after.available(),
                    threshold,
                    BizCoded.NONE));
        }
    }

    private StockLogRow log(
            StockRow row,
            StockBizType type,
            String bizNo,
            Part p,
            StockLevels after,
            String operator,
            String reason,
            BigDecimal unitCost,
            LocalDateTime now) {
        StockLogRow l = new StockLogRow();
        l.sellerId = row.sellerId;
        l.offerId = row.offerId;
        l.itemId = p.itemId();
        l.warehouseId = row.warehouseId;
        l.bizType = type.name();
        l.bizNo = bizNo;
        l.deltaAvailable = p.delta().available();
        l.deltaLocked = p.delta().locked();
        l.deltaCommitted = p.delta().committed();
        l.deltaDefective = p.delta().defective();
        l.afterAvailable = after.available();
        l.afterLocked = after.locked();
        l.afterCommitted = after.committed();
        l.afterDefective = after.defective();
        l.unitCost = unitCost;
        l.reason = reason;
        l.operator = operator;
        l.createdAt = now;
        return l;
    }
}
