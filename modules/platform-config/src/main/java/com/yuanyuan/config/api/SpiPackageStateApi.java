package com.yuanyuan.config.api;

import java.util.Set;

/**
 * SPI 包的启停清单（管理后台「扩展与接入」，平台 SPI 计划 R6，变更 platform-spi #272）。调用方：web-admin（权限 spi:manage，与审计同一事务）。
 *
 * <p>停用的包 code 存在 sys_config 的 {@value #CONFIG_KEY}（迁移登记，逗号分隔、按 code 排序）。这个键不在「参数与功能开关」页列出、
 * 也不能经 {@link ConfigAdminApi#updateConfig} 修改：启停只能走本接口（关键包二次确认与专用审计动作在调用方）。各实例的 SPI 运行时
 * 按这个键对齐包状态（启动时一次、之后定期），提交后本实例的 sys_config 快照立即清空。
 */
public interface SpiPackageStateApi {

    String CONFIG_KEY = "spi.packages.disabled";

    /** 当前停用清单（读表，不经快照）。 */
    Set<String> disabled();

    /**
     * 把一个包加入或移出停用清单（条件更新 WHERE version；清单已是目标状态时不改、版本不变）。
     *
     * @return 变更前后的清单，供调用方写审计
     * @throws com.yuanyuan.common.BizException CONFIG_KEY_NOT_FOUND（迁移未登记）、CONFIG_VERSION_CONFLICT（并发修改）
     */
    Change setDisabled(String packageCode, boolean disabled, long operatorId);

    record Change(String packageCode, Set<String> before, Set<String> after, int version) {
        public boolean changed() {
            return !before.equals(after);
        }
    }
}
