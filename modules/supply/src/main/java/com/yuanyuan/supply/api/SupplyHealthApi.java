package com.yuanyuan.supply.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 供应链健康（管理后台连接健康页与看板，S8）：各连接的健康状态与最近错误、各 Webhook 主题最近收到时间，以及积压计数。 */
public interface SupplyHealthApi {

    HealthView health();

    /**
     * @param topics 主题 → 最近收到时间（没收到过的主题不在其中）
     * @param declaredTopics 提供方声明的推送主题（提供方不可用时为空）
     */
    record ConnectionHealth(
            long supplierId,
            String supplierCode,
            String connectionId,
            String providerCode,
            String status,
            String healthStatus,
            Instant lastHealthAt,
            String lastError,
            Instant lastErrorAt,
            List<String> declaredTopics,
            Map<String, Instant> topics) {}

    /**
     * @param purchaseOrdersByStatus 未终态采购单按状态计数
     * @param acceptedNotShipped24h 受理超过 24 小时仍未发货的采购单数
     * @param openExceptions 未结工单数
     */
    record HealthView(
            List<ConnectionHealth> connections,
            Map<String, Long> purchaseOrdersByStatus,
            long acceptedNotShipped24h,
            long openExceptions,
            Instant generatedAt) {}
}
