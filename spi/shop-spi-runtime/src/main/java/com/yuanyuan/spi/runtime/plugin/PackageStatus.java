package com.yuanyuan.spi.runtime.plugin;

import java.time.Instant;
import java.util.List;

/**
 * 一个包的加载结果（健康检查 {@code spiPlugins} 与管理后台 R6 用）。
 *
 * @param code 包 code；安装前就失败（清单坏了）时为来源文件名
 * @param source 来源（{@code SHOP_PLUGINS_DIR} 下的目录名或 zip 名）
 * @param providers 包里的提供方 code（契约简名:code）
 * @param error 最近错误，没有为 {@code null}
 */
public record PackageStatus(
        String code,
        String version,
        String source,
        String type,
        boolean critical,
        State state,
        List<String> providers,
        String error,
        Instant updatedAt) {

    public enum State {
        ACTIVE,
        FAILED,
        DISABLED
    }

    public PackageStatus {
        providers = providers == null ? List.of() : List.copyOf(providers);
    }

    PackageStatus withState(State next, String nextError, Instant at) {
        return new PackageStatus(code, version, source, type, critical, next, providers, nextError, at);
    }
}
