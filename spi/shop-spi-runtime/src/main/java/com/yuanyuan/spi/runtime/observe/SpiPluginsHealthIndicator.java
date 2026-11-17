package com.yuanyuan.spi.runtime.observe;

import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.SpiPackages;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * 健康检查项 {@code spiPlugins}（平台 SPI 计划 R1 步骤 6）：列出每个包的状态、版本、类型、是否关键、提供方与最近错误。
 * 关键包不是 ACTIVE 时为 DOWN（启动时关键包失败应用就起不来，运行中被停用时在这里体现）；非关键包失败只在明细里显示 FAILED。
 */
public final class SpiPluginsHealthIndicator implements HealthIndicator {

    private final SpiPackages packages;

    public SpiPluginsHealthIndicator(SpiPackages packages) {
        this.packages = packages;
    }

    @Override
    public Health health() {
        boolean criticalDown = false;
        Map<String, Object> details = new LinkedHashMap<>();
        for (PackageStatus s : packages.statuses()) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("state", s.state().name());
            d.put("version", s.version() == null ? "" : s.version());
            d.put("type", s.type() == null ? "" : s.type());
            d.put("critical", s.critical());
            d.put("source", s.source());
            d.put("providers", s.providers());
            if (s.error() != null) {
                d.put("error", s.error());
            }
            details.put(s.code(), d);
            criticalDown |= s.critical() && s.state() != PackageStatus.State.ACTIVE;
        }
        return (criticalDown ? Health.down() : Health.up()).withDetails(details).build();
    }
}
