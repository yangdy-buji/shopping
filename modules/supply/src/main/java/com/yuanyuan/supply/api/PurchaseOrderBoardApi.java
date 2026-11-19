package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 采购单看板（管理后台「供应链 → 采购单看板」，平台 SPI 计划 S8，platform-spi #392；只读）。
 *
 * <ul>
 *   <li>{@link #board}：未终态按状态计数（八栏：待提交、提交中、待付款、待充值、需人工、已受理、履约中、已发货，没有的为 0）与三个积压指标
 *       （供应链页「非功能要求 → 监控告警」）：待提交积压（待提交超过 30 分钟）、待付款积压（待付款或待充值、提交超过 2 小时）、
 *       付款后 24 小时未发货（受理超过 24 小时仍是已受理或履约中）。
 *   <li>{@link #list}：按状态、供应商、单号（采购单号 / 订单号 / 发货单号精确匹配）筛选，新的在前。
 *   <li>{@link #detail}：状态流水（调用轨迹 {@code supply_po_call}）、续传状态只给阶段名（{@code adapter_state} 里的 stage / step，不给原文）、
 *       行、发货、关联工单；收件信息只给掩码（姓名首字母、州、邮编前 3 位），明文只在人工采购单页按单查看并记审计。
 * </ul>
 */
public interface PurchaseOrderBoardApi {

    /** 看板的八栏（顺序即页面顺序）。 */
    List<String> BOARD_STATUSES = List.of(
            "PENDING",
            "SUBMITTING",
            "AWAITING_PAYMENT",
            "AWAITING_FUNDS",
            "NEEDS_ACTION",
            "ACCEPTED",
            "IN_FULFILLMENT",
            "SHIPPED");

    BoardView board();

    /**
     * @param status 可空；PurchaseOrderStatus 名称（含终态）
     * @param supplierId 可空
     * @param keyword 可空；采购单号、订单号或发货单号
     * @param limit 1–200
     */
    List<PoSummary> list(String status, Long supplierId, String keyword, int limit);

    PoDetail detail(String poNo);

    /**
     * @param counts 八栏计数
     * @param pendingBacklog 待提交超过 30 分钟
     * @param awaitingPaymentBacklog 待付款或待充值、提交超过 2 小时
     * @param acceptedNotShipped24h 受理超过 24 小时未发货
     */
    record BoardView(
            Map<String, Long> counts,
            long pendingBacklog,
            long awaitingPaymentBacklog,
            long acceptedNotShipped24h,
            Instant generatedAt) {}

    /**
     * @param shipToMasked 掩码收件人（如「J*** · CA 941**」）
     * @param stage 续传阶段名（提交中等待供应商或人工时），没有为空
     */
    record PoSummary(
            String poNo,
            String deliveryNo,
            String orderNo,
            long supplierId,
            String supplierName,
            String providerCode,
            String connectionId,
            String status,
            String stage,
            Money expectedTotal,
            Money actualTotal,
            String shipToMasked,
            String rejectCode,
            String lastError,
            Instant promisedShipBy,
            Instant createdAt) {}

    record PoCall(String operation, String outcome, String detail, Instant at) {}

    record PoLine(
            long itemId,
            long offerId,
            String extVariantId,
            int orderQty,
            int sourceQty,
            Money expectedUnitCost,
            Money actualUnitCost) {}

    record PoShipment(
            String trackingNo,
            String carrierCode,
            String carrierName,
            String status,
            Instant shippedAt,
            Instant deliveredAt) {}

    record PoException(long id, String type, String reasonCode, String status, Instant slaDueAt) {}

    /** @param fulfillmentNo 履约单号；extOrderId 供应商订单号 */
    record PoDetail(
            PoSummary summary,
            String fulfillmentNo,
            String bizCode,
            String extOrderId,
            int routeSeq,
            int attempt,
            Instant nextAttemptAt,
            String lastAction,
            Instant submittedAt,
            Instant acceptedAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant closedAt,
            List<PoLine> lines,
            List<PoShipment> shipments,
            List<PoCall> calls,
            List<PoException> exceptions) {}
}
