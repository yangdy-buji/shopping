package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.config.api.ConfigAdminApi.ConfigChange;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“系统设置 / 参数与功能开关”（管理后台 #16；一期收尾切片 F，变更 iteration-4 #396，检查表 D1；权限 system:config）：
 * 列出 sys_config 与 feature_flag，修改已登记参数的值（按类型校验）、切换开关与改灰度规则。带 version 条件更新（冲突 409），
 * 修改与审计（旧值 → 新值，敏感值掩码）在同一事务；提交后本实例立即生效，其他实例最迟 30 秒。定时任务大盘与重放不在本页。
 */
@Tag(name = "admin-system-config")
@RestController
@RequestMapping("/api/admin/v1/system")
@RequirePermission(Permissions.SYSTEM_CONFIG)
class ConfigAdminController {

    static final String ACTION = "system:config:update";

    private final ConfigAdminApi configs;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ConfigAdminController(ConfigAdminApi configs, AuditApi audit, TransactionTemplate tx) {
        this.configs = configs;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param valueType STRING / INT / LONG / BOOL / DURATION / JSON
     * @param value 敏感键为掩码值
     */
    record ConfigItem(
            String key,
            String value,
            String valueType,
            String description,
            boolean sensitive,
            int version,
            String updatedBy,
            Instant updatedAt) {
        static ConfigItem of(ConfigAdminApi.SysConfigView v) {
            return new ConfigItem(
                    v.key(),
                    v.value(),
                    v.valueType(),
                    v.description(),
                    v.sensitive(),
                    v.version(),
                    String.valueOf(v.updatedBy()),
                    v.updatedAt());
        }
    }

    /** @param rules 灰度规则 JSON（envs、userIds、sellerIds、percentage），为空 = 开启后全量 */
    record FlagItem(
            String key,
            boolean enabled,
            String rules,
            String description,
            int version,
            String updatedBy,
            Instant updatedAt) {
        static FlagItem of(ConfigAdminApi.FeatureFlagView v) {
            return new FlagItem(
                    v.key(),
                    v.enabled(),
                    v.rules(),
                    v.description(),
                    v.version(),
                    String.valueOf(v.updatedBy()),
                    v.updatedAt());
        }
    }

    /** @param version 列表返回的版本（条件更新） @param reason 修改原因（可选，进审计） */
    record UpdateConfigRequest(String value, Integer version, String reason) {}

    record UpdateFlagRequest(Boolean enabled, String rules, Integer version, String reason) {}

    /** @param oldValue / newValue 敏感值已掩码 */
    record ConfigChangeResult(String key, String oldValue, String newValue, int version) {
        static ConfigChangeResult of(ConfigChange c) {
            return new ConfigChangeResult(c.key(), c.oldValue(), c.newValue(), c.version());
        }
    }

    @Operation(operationId = "systemListConfigs", summary = "运行参数列表（sys_config，敏感值掩码）")
    @GetMapping("/configs")
    List<ConfigItem> listConfigs() {
        return configs.listConfigs().stream().map(ConfigItem::of).toList();
    }

    @Operation(operationId = "systemUpdateConfig", summary = "修改运行参数（只限已登记的键，按类型校验，带 version；记审计；本实例立即生效，其他实例 30 秒内）")
    @PutMapping("/configs/{key}")
    ConfigChangeResult updateConfig(
            @PathVariable String key, @RequestBody UpdateConfigRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null || req.version() == null) {
            throw versionRequired();
        }
        ConfigChange c = tx.execute(s -> {
            ConfigChange change =
                    configs.updateConfig(new ConfigAdminApi.UpdateConfigCommand(key, req.value(), req.version(), op));
            record(http, op, change, req.reason());
            return change;
        });
        return ConfigChangeResult.of(c);
    }

    @Operation(operationId = "systemListFlags", summary = "功能开关列表（feature_flag）")
    @GetMapping("/feature-flags")
    List<FlagItem> listFlags() {
        return configs.listFlags().stream().map(FlagItem::of).toList();
    }

    @Operation(operationId = "systemUpdateFlag", summary = "切换功能开关 / 修改灰度规则（规则整体替换，为空 = 全量；带 version；记审计；30 秒内全部实例生效）")
    @PutMapping("/feature-flags/{key}")
    ConfigChangeResult updateFlag(
            @PathVariable String key, @RequestBody UpdateFlagRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null || req.version() == null || req.enabled() == null) {
            throw versionRequired();
        }
        ConfigChange c = tx.execute(s -> {
            ConfigChange change = configs.updateFlag(
                    new ConfigAdminApi.UpdateFlagCommand(key, req.enabled(), req.rules(), req.version(), op));
            record(http, op, change, req.reason());
            return change;
        });
        return ConfigChangeResult.of(c);
    }

    private static BizException versionRequired() {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.configVersionRequired"));
    }

    private void record(HttpServletRequest http, long operator, ConfigChange c, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("oldValue", c.oldValue());
        detail.put("newValue", c.newValue());
        detail.put("version", c.version());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                ACTION,
                c.kind(),
                c.key(),
                detail,
                reason == null || reason.isBlank() ? null : reason.strip(),
                http.getRemoteAddr()));
    }
}
