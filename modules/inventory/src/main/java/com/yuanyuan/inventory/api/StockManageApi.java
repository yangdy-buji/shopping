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
