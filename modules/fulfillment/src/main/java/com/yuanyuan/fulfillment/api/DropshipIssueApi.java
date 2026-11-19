package com.yuanyuan.fulfillment.api;

import java.time.Instant;
import java.util.List;

/**
 * 直发发货单的待办（{@code delivery_order.supplier_issue}，平台 SPI 计划 S6 写入、S8 在后台「供应链 → 异常工单 → 发货单待办」展示与处理，
 * 变更 platform-spi #397）。待办取值：HANDOFF_FAILED（交接 5 次失败）、PurchaseOrderFailed 的原因码（OUT_OF_STOCK、ADDRESS_UNREACHABLE、
 * PRODUCT_DELISTED、PRICE_CHANGED、ACCOUNT_SUSPENDED、NO_SOURCE、OTHER）、CARRIER_UNMAPPED、DELIVERY_UNCONFIRMED（出库后超期仍无签收，#398）。
 * 审计由调用方（web-admin）记。
 */
public interface DropshipIssueApi {

    String HANDOFF_FAILED = "HANDOFF_FAILED";
    String DELIVERY_UNCONFIRMED = "DELIVERY_UNCONFIRMED";

    /**
     * 有待办的直发发货单，最近更新的在前。
     *
     * @param issue 可空：只看某种待办
     * @param limit 1–500
     */
    List<DropshipIssueView> list(String issue, int limit);

    /**
     * 重新交接：只对 HANDOFF_FAILED 且还没有采购单的发货单——次数清零、立即到期、清除待办，下一轮 {@code fulfillment.supplier-handoff} 再交接
     * （开关 {@code supply.handoff}）。其他情况 {@code FUL_DROPSHIP_ISSUE_STATE}。
     */
    DropshipIssueView retryHandoff(String deliveryNo);

    /** 标记已处理（运营已在别处处理，如换源、取消退款、补录承运商映射）：清除待办；没有待办 {@code FUL_DROPSHIP_ISSUE_STATE}。 */
    DropshipIssueView resolve(String deliveryNo);

    /**
     * @param status 发货单状态
     * @param supplierPoNo 当前采购单号，没交接为空
     */
    record DropshipIssueView(
            String deliveryNo,
            String orderNo,
            String status,
            String supplierPoNo,
            String issue,
            int handoffAttempts,
            Instant currentShipBy,
            Instant shippedAt,
            Instant updatedAt) {}
}
