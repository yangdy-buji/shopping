package com.yuanyuan.inventory.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 管理后台库存管理（由 web-admin 调用并传入 sellerId；二期商家端复用）。所有写操作按 sellerId 隔离。
 * 商品名称、sellerSku 与到货通知订阅人数不在本模块（库存不能调用商品），由 web-admin 补充。
 */
public interface StockManageApi {

    PageResult<StockRowView> listStock(StockListQuery query);

    /**
     * 入库 / 调整 / 盘点 / 报损 / 残次处置（SCRAP / RTV / LIQUIDATE / HAZMAT_DISPOSAL），先建 DRAFT 调整单，确认后才变更库存。
     * 幂等键 (sellerId, requestId)：重复提交返回首次的调整单号。
     */
    String submitAdjustment(AdjustmentCommand cmd);

    /** 确认调整单：写 stock 与 stock_log，INBOUND 同时更新移动加权成本。已确认的重复确认直接返回。 */
    void confirmAdjustment(long sellerId, String adjustmentNo, long operatorId);

    /** 取消 DRAFT 调整单（已取消的重复取消直接返回）。 */
    void cancelAdjustment(long sellerId, String adjustmentNo, long operatorId);

    PageResult<AdjustmentView> listAdjustments(AdjustmentQuery query);

    void setSafetyStock(SetSafetyStockCommand cmd);

    PageResult<StockLogView> listLogs(StockLogQuery query);

    /**
     * 期初库存（切片 D2，变更 iteration-4 #405）：上线前一次性录入各仓的期初数量与单位成本。建 OPENING 调整单并当场确认（同一事务）：
     * 数量（可为 0）加到可售，按单价更新移动加权成本；已在库但没有成本的数量一并按该单价计价。发 StockValueChanged，结算记
     * 借 INVENTORY_ASSET、贷 OPENING_BALANCE_EQUITY。每个仓只允许一次（requestId = OPENING:{仓 id}），已录入抛
     * INV_ADJUSTMENT_STATE（.openingAlreadyRecorded）；之后的差异用盘点（STOCKTAKE）处理。调用方负责审计。
     *
     * @return 调整单号
     */
    default String recordOpeningBalance(OpeningBalanceCommand cmd) {
        throw new UnsupportedOperationException("recordOpeningBalance");
    }

    /** 已录入的期初库存（每仓至多一张 OPENING 调整单），按仓 id 升序。 */
    default List<AdjustmentView> listOpeningBalances(long sellerId) {
        return List.of();
    }

    /**
     * 供应商虚拟仓可售数同步（供应链 S1，评审页 B5；总控决定 S1-1：由供应链在处理供应商库存变化时同步调用，库存不订阅供应链事件）。
     * 只允许 SUPPLIER 仓（否则 INV_NOT_SUPPLIER_WAREHOUSE）；开关 inventory.supplier-warehouse 关闭时 INV_SUPPLIER_WAREHOUSE_DISABLED。
     * 目标可售 = min(报告数 − 安全水位, 上限)，新 available = max(0, 目标 − 已预占 − 已扣减未出库)（安全水位与行上 safety_stock 的关系见
     * domain SupplierAvailability）；observedAt 早于行上最近一次同步的旧报文忽略；该仓没有该 offer 的行时先建行。
     * 数量变化经唯一变更路径记 stock_log（SUPPLIER_SYNC，biz_no = requestId），照常维护有货并发 StockChanged / StockLow；
     * 不涉及成本（虚拟仓不记库存价值）。幂等键 requestId（同一 requestId 已记过流水直接返回）。与调用方同一事务（REQUIRED）。
     */
    default SupplierSyncResult syncSupplierAvailable(SyncSupplierStockCommand cmd) {
        throw new UnsupportedOperationException("syncSupplierAvailable");
    }

    /**
     * @param reported 供应商报告的可用数（非负整数）
     * @param cap offer 上限（非负整数），为空表示不设上限
     * @param observedAt 供应商侧观测时间（推送报文时间或拉取时间），用于丢弃乱序旧报文
     * @param requestId 幂等键（≤ 64），记为流水 biz_no
     */
    record SyncSupplierStockCommand(
            long sellerId,
            long warehouseId,
            long offerId,
            long productId,
            BigDecimal reported,
            BigDecimal cap,
            Instant observedAt,
            String requestId) {}

    /**
     * @param outcome APPLIED（已按报文更新，可售数可能不变）/ STALE（观测时间早于最近一次同步，忽略）/ DUPLICATE（同一 requestId 已处理）
     * @param available 处理后该行的可售数
     */
    record SupplierSyncResult(String outcome, BigDecimal available) {
        public static final String APPLIED = "APPLIED";
        public static final String STALE = "STALE";
        public static final String DUPLICATE = "DUPLICATE";
    }

    /** 期初库存命令：lines 的 unitCost 必填（≥ 0），数量为非负整数。 */
    record OpeningBalanceCommand(
            long sellerId, long warehouseId, List<AdjustmentLine> lines, String remark, long operatorId) {}

    /**
     * @param keyword 一期只按 offerId / productId 精确匹配（数字）；按标题、sellerSku 搜索由 web-admin 经商品模块解析为 offerIds
     * @param offerIds 可空；非空时只查这些 offer
     */
    record StockListQuery(
            long sellerId,
            Long warehouseId,
            String keyword,
            Boolean lowStockOnly,
            List<Long> offerIds,
            PageQuery page) {}

    /** lowStockThreshold 为生效阈值（行上为空时取商家默认值）。 */
    record StockRowView(
            long offerId,
            long productId,
            long warehouseId,
            String warehouseCode,
            BigDecimal available,
            BigDecimal locked,
            BigDecimal committed,
            BigDecimal defective,
            BigDecimal safetyStock,
            BigDecimal lowStockThreshold,
            boolean lowStock,
            boolean inStock,
            Instant updatedAt) {}

    /**
     * @param quantity INBOUND / ADJUST 为增量（ADJUST 可负）；STOCKTAKE 为实盘可售数；DAMAGE 与处置类为正数
     * @param unitCost INBOUND 必填：采购单价（含入库运费分摊）
     */
    record AdjustmentLine(long offerId, BigDecimal quantity, BigDecimal unitCost) {}

    /** @param type INBOUND / ADJUST / STOCKTAKE / DAMAGE / SCRAP / RTV / LIQUIDATE / HAZMAT_DISPOSAL */
    record AdjustmentCommand(
            String requestId,
            long sellerId,
            long warehouseId,
            String type,
            List<AdjustmentLine> lines,
            String remark,
            String supplierName,
            String poRef,
            BigDecimal recoveryAmount,
            long operatorId) {}

    record AdjustmentQuery(long sellerId, String status, PageQuery page) {}

    record AdjustmentItemView(
            long offerId,
            BigDecimal quantity,
            BigDecimal unitCost,
            BigDecimal beforeAvailable,
            BigDecimal afterAvailable) {}

    record AdjustmentView(
            String adjustmentNo,
            long warehouseId,
            String type,
            String status,
            String remark,
            String supplierName,
            String poRef,
            BigDecimal recoveryAmount,
            long operatorId,
            Instant createdAt,
            Instant confirmedAt,
            List<AdjustmentItemView> items) {}

    /** @param lowStockThreshold 为空表示用商家默认阈值 */
    record SetSafetyStockCommand(
            long sellerId,
            long offerId,
            long warehouseId,
            BigDecimal safetyStock,
            BigDecimal lowStockThreshold,
            long operatorId) {}

    record StockLogQuery(
            long sellerId, Long offerId, Long warehouseId, String bizNo, Instant from, Instant to, PageQuery page) {}

    record StockLogView(
            long id,
            long offerId,
            long warehouseId,
            String bizType,
            String bizNo,
            long itemId,
            BigDecimal deltaAvailable,
            BigDecimal deltaLocked,
            BigDecimal deltaCommitted,
            BigDecimal deltaDefective,
            BigDecimal afterAvailable,
            BigDecimal afterLocked,
            BigDecimal afterCommitted,
            BigDecimal afterDefective,
            String reason,
            String operator,
            Instant createdAt) {}
}
