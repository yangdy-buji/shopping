package com.yuanyuan.web.admin.supply;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.observe.RecentCalls;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.supply.api.SupplyHealthApi;
import com.yuanyuan.supply.api.SupplyHealthApi.ConnectionHealth;
import com.yuanyuan.supply.api.SupplyHealthApi.HealthView;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：连接健康（平台 SPI 计划 S8 步骤 7，变更 platform-spi #396；只读，supply:read）。每个连接的健康状态、最近错误、提供方声明的推送主题
 * 与各主题最近收到时间（{@code SupplyHealthApi}）；调用量与失败率取运行时的近一小时滚动窗口（{@code SpiInvoker.recentCalls}，与「扩展与接入」同源，
 * 按接入包统计、本实例口径；跨实例全量看 Prometheus 的 shop.spi.calls）。提供方找不到所在的包时 {@code callStats} 为空，页面显示「未接入」。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/health")
class SupplyHealthAdminController {

    private final SupplyHealthApi health;
    private final SpiInvoker spi;

    SupplyHealthAdminController(SupplyHealthApi health, SpiInvoker spi) {
        this.health = health;
        this.spi = spi;
    }

    /** @param failureRate 0–1 */
    record SupCallStats(String packageCode, long calls, long failures, double failureRate, Instant lastFailureAt) {}

    record SupConnectionHealth(
            String supplierId,
            String supplierCode,
            String connectionId,
            String providerCode,
            String status,
            String healthStatus,
            Instant lastHealthAt,
            String lastError,
            Instant lastErrorAt,
            List<String> declaredTopics,
            Map<String, Instant> topics,
            SupCallStats callStats) {}

    record SupHealth(
            List<SupConnectionHealth> connections,
            Map<String, Long> purchaseOrdersByStatus,
            long acceptedNotShipped24h,
            long openExceptions,
            Instant generatedAt) {}

    @Operation(operationId = "supplyHealth", summary = "连接健康：状态、最近错误、推送主题最近收到时间、近一小时调用量与失败率（本实例）")
    @GetMapping
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    SupHealth health() {
        HealthView h = health.health();
        List<PackageStatus> packages = spi.packages();
        return new SupHealth(
                h.connections().stream()
                        .map(c -> new SupConnectionHealth(
                                String.valueOf(c.supplierId()),
                                c.supplierCode(),
                                c.connectionId(),
                                c.providerCode(),
                                c.status(),
                                c.healthStatus(),
                                c.lastHealthAt(),
                                c.lastError(),
                                c.lastErrorAt(),
                                c.declaredTopics(),
                                c.topics(),
                                stats(c, packages)))
                        .toList(),
                h.purchaseOrdersByStatus(),
                h.acceptedNotShipped24h(),
                h.openExceptions(),
                h.generatedAt());
    }

    private SupCallStats stats(ConnectionHealth c, List<PackageStatus> packages) {
        return packageOf(c.providerCode(), packages)
                .map(code -> {
                    RecentCalls.Stats s = spi.recentCalls(code);
                    return new SupCallStats(
                            code,
                            s.calls(),
                            s.failures(),
                            s.failureRate(),
                            s.lastFailure() == null ? null : s.lastFailure().at());
                })
                .orElse(null);
    }

    /**
     * 提供了该货源提供方的包：包状态里的提供方写作「实现类简名:code」（如 ManualSupplierProvider:manual），按货源契约的命名约定
     * （实现类名以 SupplierProvider 结尾）与 code 匹配。
     */
    static Optional<String> packageOf(String providerCode, List<PackageStatus> packages) {
        return packages.stream()
                .filter(p -> p.providers().stream().anyMatch(x -> x.endsWith("SupplierProvider:" + providerCode)))
                .map(PackageStatus::code)
                .findFirst();
    }
}
