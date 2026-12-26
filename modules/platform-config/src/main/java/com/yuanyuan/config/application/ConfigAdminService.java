package com.yuanyuan.config.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.domain.ConfigValues;
import com.yuanyuan.config.infrastructure.FeatureFlagMapper;
import com.yuanyuan.config.infrastructure.FeatureFlagRow;
import com.yuanyuan.config.infrastructure.SysConfigMapper;
import com.yuanyuan.config.infrastructure.SysConfigRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link ConfigAdminApi} 实现（一期收尾切片 F，变更 iteration-4 #396）。修改与调用方的审计在同一事务（REQUIRED）；
 * 提交后才清空本实例快照并广播给其他实例——提交前清空的话，并发读取可能在提交前重新加载旧值并再缓存 30 秒。
 */
@Service
class ConfigAdminService implements ConfigAdminApi {

    private static final Logger log = LoggerFactory.getLogger(ConfigAdminService.class);
    static final String SYS_CONFIG = "SYS_CONFIG";
    static final String FEATURE_FLAG = "FEATURE_FLAG";

    /**
     * 有专用页面与权限的键，不在参数页列出也不能在这里改（平台 SPI 计划 R6，变更 platform-spi #272）：SPI 包启停清单只经
     * {@link com.yuanyuan.config.api.SpiPackageStateApi}（spi:manage、关键包二次确认、专用审计动作）。
     */
    static final java.util.Set<String> RESERVED_KEYS =
            java.util.Set.of(com.yuanyuan.config.api.SpiPackageStateApi.CONFIG_KEY, LOGISTICS_PROVIDER);

    /** 保留键里经 {@link #updateDedicatedConfig} 修改的（当前物流提供方，cn-#126）。 */
    private static final java.util.Set<String> DEDICATED_KEYS = java.util.Set.of(LOGISTICS_PROVIDER);

    /** 电子发票运费行税收分类编码（中国站 cn-#39；invoice 模块读同名键）。 */
    static final String INVOICE_FREIGHT_TAX_CODE = "invoice.freight-tax-code";
    /** 邀约内测的受邀手机号（中国站 cn-#108，user 模块读取）。 */
    static final String INVITE_ONLY_PHONES = "site.invite-only.phones";

    private final SysConfigMapper configs;
    private final FeatureFlagMapper flags;
    private final DbSysConfig sysConfig;
    private final DbFeatureFlags featureFlags;
    private final Clock clock;

    ConfigAdminService(
            SysConfigMapper configs,
            FeatureFlagMapper flags,
            DbSysConfig sysConfig,
            DbFeatureFlags featureFlags,
            Clock clock) {
        this.configs = configs;
        this.flags = flags;
        this.sysConfig = sysConfig;
        this.featureFlags = featureFlags;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SysConfigView> listConfigs() {
        return configs.selectList(new QueryWrapper<SysConfigRow>().orderByAsc("config_key")).stream()
                .filter(r -> !RESERVED_KEYS.contains(r.configKey))
                .map(ConfigAdminService::view)
                .toList();
    }

    private static SysConfigView view(SysConfigRow r) {
        boolean sensitive = ConfigValues.sensitive(r.configKey);
        return new SysConfigView(
                r.configKey,
                sensitive ? ConfigValues.mask(r.configValue) : r.configValue,
                r.valueType,
                r.description,
                sensitive,
                r.version == null ? 0 : r.version,
                r.updatedBy == null ? 0 : r.updatedBy,
                instant(r.updatedAt));
    }

    @Override
    @Transactional(readOnly = true)
    public SysConfigView dedicatedConfig(String key) {
        SysConfigRow row = DEDICATED_KEYS.contains(key) ? configs.selectById(key) : null;
        if (row == null) {
            throw new BizException(ConfigError.CONFIG_KEY_NOT_FOUND);
        }
        return view(row);
    }

    @Override
    @Transactional
    public ConfigChange updateDedicatedConfig(UpdateConfigCommand cmd) {
        SysConfigRow row = DEDICATED_KEYS.contains(cmd.key()) ? configs.selectById(cmd.key()) : null;
        if (row == null) {
            throw new BizException(ConfigError.CONFIG_KEY_NOT_FOUND);
        }
        String reason = ConfigValues.invalidReason(row.valueType, cmd.value());
        if (reason != null) {
            throw invalid(reason);
        }
        return save(row, cmd, false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FeatureFlagView> listFlags() {
        return flags.selectList(new QueryWrapper<FeatureFlagRow>().orderByAsc("flag_key")).stream()
                .map(r -> new FeatureFlagView(
                        r.flagKey,
                        Boolean.TRUE.equals(r.enabled),
                        r.rules,
                        r.description,
                        r.version == null ? 0 : r.version,
                        r.updatedBy == null ? 0 : r.updatedBy,
                        instant(r.updatedAt)))
                .toList();
    }

    @Override
    @Transactional
    public ConfigChange updateConfig(UpdateConfigCommand cmd) {
        SysConfigRow row =
                cmd.key() == null || RESERVED_KEYS.contains(cmd.key()) ? null : configs.selectById(cmd.key());
        if (row == null) {
            throw new BizException(ConfigError.CONFIG_KEY_NOT_FOUND);
        }
        String reason = ConfigValues.invalidReason(row.valueType, cmd.value());
        if (reason != null) {
            throw invalid(reason);
        }
        if (com.yuanyuan.common.config.InclusiveTaxRates.KEY.equals(row.configKey)) {
            // 价内含税税率表（中国站 cn-#37）：保存时按同一解析器校验，税务与上架判定不会读到格式错误的值
            try {
                com.yuanyuan.common.config.InclusiveTaxRates.parse(cmd.value());
            } catch (IllegalArgumentException e) {
                throw invalid("inclusiveTaxRates");
            }
        }
        if (INVOICE_FREIGHT_TAX_CODE.equals(row.configKey)
                && !cmd.value().isBlank()
                && !cmd.value().strip().matches("\\d{19}")) {
            // 电子发票运费行的税收分类编码（中国站 cn-#39）：空或 19 位数字
            throw invalid("invoiceFreightTaxCode");
        }
        boolean phones = INVITE_ONLY_PHONES.equals(row.configKey);
        if (phones && !ConfigValues.phoneList(cmd.value())) {
            throw invalid("invitePhones");
        }
        return save(row, cmd, phones);
    }

    /** 按版本条件更新并在提交后刷新各实例的快照；@param masked 返回给审计的新旧值一律掩码 */
    private ConfigChange save(SysConfigRow row, UpdateConfigCommand cmd, boolean masked) {
        String value = ConfigValues.normalize(row.valueType, cmd.value());
        int n = configs.update(
                null,
                new UpdateWrapper<SysConfigRow>()
                        .set("config_value", value)
                        .set("updated_by", cmd.operatorId())
                        .set("updated_at", now())
                        .setSql("version = version + 1")
                        .eq("config_key", row.configKey)
                        .eq("version", cmd.expectedVersion()));
        if (n == 0) {
            throw new BizException(ConfigError.CONFIG_VERSION_CONFLICT);
        }
        afterCommit(sysConfig::invalidateEverywhere);
        // 手机号名单是个人信息：审计里只留掩码（cn-#108）
        boolean sensitive = masked || ConfigValues.sensitive(row.configKey);
        log.info("sys_config {} changed by staff {}", row.configKey, cmd.operatorId());
        return new ConfigChange(
                SYS_CONFIG,
                row.configKey,
                sensitive ? ConfigValues.mask(row.configValue) : row.configValue,
                sensitive ? ConfigValues.mask(value) : value,
                cmd.expectedVersion() + 1);
    }

    @Override
    @Transactional
    public ConfigChange updateFlag(UpdateFlagCommand cmd) {
        FeatureFlagRow row = cmd.key() == null ? null : flags.selectById(cmd.key());
        if (row == null) {
            throw new BizException(ConfigError.CONFIG_KEY_NOT_FOUND);
        }
        String reason = ConfigValues.invalidRules(cmd.rules());
        if (reason != null) {
            throw invalid(reason);
        }
        String rules = cmd.rules() == null || cmd.rules().isBlank()
                ? null
                : cmd.rules().strip();
        int n = flags.update(
                null,
                new UpdateWrapper<FeatureFlagRow>()
                        .set("enabled", cmd.enabled())
                        .set("rules", rules)
                        .set("updated_by", cmd.operatorId())
                        .set("updated_at", now())
                        .setSql("version = version + 1")
                        .eq("flag_key", row.flagKey)
                        .eq("version", cmd.expectedVersion()));
        if (n == 0) {
            throw new BizException(ConfigError.CONFIG_VERSION_CONFLICT);
        }
        afterCommit(featureFlags::invalidateEverywhere);
        log.info("feature_flag {} set enabled={} by staff {}", row.flagKey, cmd.enabled(), cmd.operatorId());
        return new ConfigChange(
                FEATURE_FLAG,
                row.flagKey,
                flagText(Boolean.TRUE.equals(row.enabled), row.rules),
                flagText(cmd.enabled(), rules),
                cmd.expectedVersion() + 1);
    }

    static String flagText(boolean enabled, String rules) {
        return (enabled ? "on" : "off") + (rules == null || rules.isBlank() ? "" : " " + rules);
    }

    private static BizException invalid(String variant) {
        return new BizException(
                ConfigError.CONFIG_VALUE_INVALID, MessageText.variant(ConfigError.CONFIG_VALUE_INVALID, variant));
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
