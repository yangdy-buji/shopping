package com.yuanyuan.config.api;

import java.time.Instant;
import java.util.List;

/**
 * 管理后台“系统设置 / 参数与功能开关”（管理后台 #16；一期收尾切片 F，变更 iteration-4 #396，检查表 D1）。调用方：web-admin
 * （权限 system:config，与 AuditApi.record 在同一事务内调用；审计不在本模块，平台配置不依赖用户模块）。
 * <ul>
 *   <li>只能修改迁移已登记的键（不新建、不删除）；sys_config 按 value_type 校验；条件更新 WHERE version = expectedVersion，0 行即冲突；</li>
 *   <li>热生效：事务提交后清空本实例的进程内快照（下一次读取即为新值），并广播失效给其他实例（另一 web 副本、worker；Redis pub/sub，收到即重载），广播丢失时其他实例最迟 30 秒；</li>
 *   <li>敏感键（键名含 secret / password / token / api-key）的值在视图与变更结果中掩码。</li>
 * </ul>
 */
public interface ConfigAdminApi {

    /** 当前物流提供方（中国站 cn-#126）：在“物流与发货设置”切换，channel-logistics 读同名键。 */
    String LOGISTICS_PROVIDER = "logistics.current-provider";

    List<SysConfigView> listConfigs();

    List<FeatureFlagView> listFlags();

    /** @return 变更前后的值（敏感键已掩码），供调用方写审计 */
    ConfigChange updateConfig(UpdateConfigCommand cmd);

    /**
     * 有专用页面的键的当前值（{@link #LOGISTICS_PROVIDER}）：不在参数页列出，也不能经 {@link #updateConfig} 改；别的键报 CONFIG_KEY_NOT_FOUND。
     */
    SysConfigView dedicatedConfig(String key);

    /** 修改有专用页面的键；取值是否合法由专用页面的接口先校验，条件更新、热生效同 {@link #updateConfig}。 */
    ConfigChange updateDedicatedConfig(UpdateConfigCommand cmd);

    /** 开关：enabled 与规则 JSON（整体替换；为空 = 开启后全量），规则须能解析为环境 / 白名单 / 百分比规则。 */
    ConfigChange updateFlag(UpdateFlagCommand cmd);

    /** @param value 敏感键为掩码值 */
    record SysConfigView(
            String key,
            String value,
            String valueType,
            String description,
            boolean sensitive,
            int version,
            long updatedBy,
            Instant updatedAt) {}

    record FeatureFlagView(
            String key,
            boolean enabled,
            String rules,
            String description,
            int version,
            long updatedBy,
            Instant updatedAt) {}

    record UpdateConfigCommand(String key, String value, int expectedVersion, long operatorId) {}

    record UpdateFlagCommand(String key, boolean enabled, String rules, int expectedVersion, long operatorId) {}

    /**
     * @param kind SYS_CONFIG / FEATURE_FLAG
     * @param oldValue 修改前（开关为 enabled 与规则，敏感值掩码）
     * @param newValue 修改后
     * @param version 修改后的版本
     */
    record ConfigChange(String kind, String key, String oldValue, String newValue, int version) {}
}
