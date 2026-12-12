package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockManageApi.SupplierSyncResult;
import com.yuanyuan.inventory.api.StockManageApi.SyncSupplierStockCommand;
import com.yuanyuan.inventory.domain.AdjustmentType;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.domain.SupplierAvailability;
import com.yuanyuan.inventory.domain.WarehouseType;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 供应商虚拟仓可售数同步（供应链 S1，{@code StockManageApi.syncSupplierAvailable} 的实现）：校验 → 幂等 → 行锁 → 丢弃旧报文 →
 * 按 {@link SupplierAvailability} 算新可售 → 经 {@link StockLedger}（唯一数量变更路径）写 SUPPLIER_SYNC 流水、维护有货、发事件 →
 * 记下报告数与观测时间。没有成本、不发 StockValueChanged（虚拟仓不记库存价值）。随调用方事务。
 */
@Component
class SupplierStockSync {

    static final String SAFETY_DEFAULT_KEY = "inventory.supplier.safety-default";
    static final String SAFETY_RATIO_KEY = "inventory.supplier.safety-ratio";
    static final String OPERATOR = "SUPPLIER_SYNC";

    private final StockLedger ledger;
    private final StockMapper stocks;
    private final StockLogMapper logs;
    private final Warehouses warehouses;
    private final FeatureFlags flags;
    private final SysConfig config;

    SupplierStockSync(
            StockLedger ledger,
            StockMapper stocks,
            StockLogMapper logs,
            Warehouses warehouses,
            FeatureFlags flags,
            SysConfig config) {
        this.ledger = ledger;
        this.stocks = stocks;
        this.logs = logs;
        this.warehouses = warehouses;
        this.flags = flags;
        this.config = config;
    }

    /**
     * 供应商虚拟仓库存同步（须在调用方事务内；开关关闭时拒绝）：按 requestId 去重，首次同步先建库存行；观察时间早于上次同步的丢弃（STALE）。
     * 可售量由 {@link SupplierAvailability#available} 按上报量、上限、安全库存（行上未设时按缺省件数与比例）及已锁定、已扣减算出，与当前可售量的差额记 SUPPLIER_SYNC 流水，
     * 并记下上报量与观察时间。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    SupplierSyncResult sync(SyncSupplierStockCommand cmd) {
        if (!flags.isOn(WarehouseAdminService.SUPPLIER_FLAG)) {
            throw new BizException(InventoryError.INV_SUPPLIER_WAREHOUSE_DISABLED);
        }
        validate(cmd);
        WarehouseRow wh = warehouses.ofSeller(cmd.sellerId(), cmd.warehouseId());
        if (!WarehouseType.isSupplier(wh.type)) {
            throw new BizException(InventoryError.INV_NOT_SUPPLIER_WAREHOUSE);
        }
        String bizType = StockBizType.SUPPLIER_SYNC.name();
        StockRow row = ledger.lock(cmd.offerId(), cmd.warehouseId());
        if (row != null && logs.exists(bizType, cmd.requestId(), cmd.offerId(), cmd.warehouseId()) > 0) {
            return new SupplierSyncResult(SupplierSyncResult.DUPLICATE, row.available);
        }
        if (row == null) {
            // 第一次同步建行（同确认调整单的建行路径：INSERT … ON DUPLICATE KEY 再加锁，记 INIT 流水）
            StockLedger.Created c =
                    ledger.createZeroRow(cmd.sellerId(), cmd.offerId(), cmd.productId(), cmd.warehouseId());
            row = c.row();
            if (c.created()) {
                ledger.apply(
                        row,
                        StockBizType.INIT,
                        String.valueOf(cmd.offerId()),
                        List.of(new StockLedger.Part(cmd.offerId(), StockDelta.ZERO)),
                        OPERATOR,
                        "FIRST_SUPPLIER_SYNC",
                        null);
            }
        }
        if (row.sellerId != cmd.sellerId()) {
            throw new BizException(InventoryError.INV_STOCK_NOT_FOUND);
        }
        LocalDateTime observedAt =
                LocalDateTime.ofInstant(cmd.observedAt(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        if (row.extSyncedAt != null && observedAt.isBefore(row.extSyncedAt)) {
            return new SupplierSyncResult(SupplierSyncResult.STALE, row.available);
        }
        BigDecimal defaultSafety = SupplierAvailability.defaultSafety(
                cmd.reported(),
                BigDecimal.valueOf(config.getInt(SAFETY_DEFAULT_KEY, 5)),
                new BigDecimal(config.getString(SAFETY_RATIO_KEY, "0.10").trim()));
        BigDecimal target = SupplierAvailability.available(
                cmd.reported(), cmd.cap(), row.safetyStock, defaultSafety, row.locked, row.committed);
        BigDecimal change = target.subtract(row.available);
        if (change.signum() != 0) {
            ledger.apply(
                    row,
                    StockBizType.SUPPLIER_SYNC,
                    cmd.requestId(),
                    List.of(new StockLedger.Part(cmd.offerId(), StockDelta.available(change))),
                    OPERATOR,
                    "reported=" + cmd.reported().stripTrailingZeros().toPlainString()
                            + (cmd.cap() == null
                                    ? ""
                                    : " cap=" + cmd.cap().stripTrailingZeros().toPlainString()),
                    null);
        }
        stocks.updateSupplierSync(row.id, cmd.reported(), observedAt);
        return new SupplierSyncResult(SupplierSyncResult.APPLIED, row.available);
    }

    private static void validate(SyncSupplierStockCommand cmd) {
        if (cmd.requestId() == null
                || cmd.requestId().isBlank()
                || cmd.requestId().length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.requestIdRequired"));
        }
        if (cmd.observedAt() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.supplierObservedAtRequired"));
        }
        if (!wholeNonNegative(cmd.reported()) || (cmd.cap() != null && !wholeNonNegative(cmd.cap()))) {
            throw new BizException(
                    InventoryError.INV_QUANTITY_INVALID,
                    MessageText.variant(InventoryError.INV_QUANTITY_INVALID, "wholeNumber"));
        }
    }

    private static boolean wholeNonNegative(BigDecimal q) {
        return q != null && q.signum() >= 0 && AdjustmentType.isWhole(q);
    }
}
