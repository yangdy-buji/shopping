package com.yuanyuan.spi.runtime.ext;

import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionMatch;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/**
 * 平台默认实现与场景实现共用的 bmf 排序与中断口径（平台 SPI 计划 R3、R4）。bmf 先按优先级、再按实现名排，所以：
 *
 * <ul>
 *   <li>同一来源内：{@code priority × 2 + 是否带商家条件}——priority 小的先，相同时平台实现先于带 {@code seller:} 的实现（与 R3 之前的执行器相同）；
 *   <li>场景实现整体排在平台默认实现之前（SPI 规范页：业务包 → 场景包 → 平台默认包）：在 {@link #SCENE_BASE} 起的负数段里，先按配置声明的
 *       场景先后（{@code shop.spi.scene-order}），再按上面的口径。
 * </ul>
 */
final class ExtensionOrdering {

    /** 场景实现的序号起点（平台实现的序号为非负数）。 */
    static final int SCENE_BASE = -(1 << 30);

    /** 每个声明位次占的序号宽度：{@code priority × 2 + 1} 须小于它。 */
    static final int RANK_WIDTH = 1 << 16;

    /** 场景实现的 {@code @Extension.priority} 上限（不含）。 */
    static final int MAX_SCENE_PRIORITY = RANK_WIDTH / 2;

    /** 声明位次上限（不含），保证序号不越过平台段。 */
    static final int MAX_RANK = (-SCENE_BASE) / RANK_WIDTH;

    private ExtensionOrdering() {}

    /** 同一来源内的序号。 */
    static int withinSource(int priority, ExtensionMatch match) {
        return Math.addExact(Math.multiplyExact(priority, 2), match.sellerScoped() ? 1 : 0);
    }

    /** 场景实现的序号：{@code rank} 是该扩展点上声明的场景位次（未声明为 0）。 */
    static int scene(int rank, int priority, ExtensionMatch match) {
        if (rank < 0 || rank >= MAX_RANK) {
            throw new IllegalArgumentException("scene rank out of range: " + rank);
        }
        if (priority < 0 || priority >= MAX_SCENE_PRIORITY) {
            throw new IllegalArgumentException(
                    "scene extension priority must be in [0, " + MAX_SCENE_PRIORITY + "): " + priority);
        }
        return SCENE_BASE + rank * RANK_WIDTH + withinSource(priority, match);
    }

    /** 失败后是否不再执行后面的实现：拒绝，或「取第一个」。 */
    static boolean interruptOnError(ExtensionPointSpec spec) {
        return spec.onFailure() == FailureMode.REJECT || spec.policy() == ExecutionPolicy.FIRST_MATCH;
    }
}
