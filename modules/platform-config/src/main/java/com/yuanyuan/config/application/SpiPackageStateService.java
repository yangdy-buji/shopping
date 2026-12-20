package com.yuanyuan.config.application;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.SpiPackageStateApi;
import com.yuanyuan.config.infrastructure.SysConfigMapper;
import com.yuanyuan.config.infrastructure.SysConfigRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** {@link SpiPackageStateApi} 实现（平台 SPI 计划 R6，变更 platform-spi #272）：sys_config 一行，条件更新，提交后清空本实例快照并广播给其他实例。 */
@Service
class SpiPackageStateService implements SpiPackageStateApi {

    private static final Logger log = LoggerFactory.getLogger(SpiPackageStateService.class);

    private final SysConfigMapper configs;
    private final DbSysConfig sysConfig;
    private final Clock clock;

    SpiPackageStateService(SysConfigMapper configs, DbSysConfig sysConfig, Clock clock) {
        this.configs = configs;
        this.sysConfig = sysConfig;
        this.clock = clock;
    }

    /** 与运行时 {@code SpiPackageStates.parse} 同一写法：逗号或空白分隔、去重排序。 */
    static Set<String> parse(String value) {
        if (value == null || value.isBlank()) {
            return Collections.emptySortedSet();
        }
        return Arrays.stream(value.split("[,\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> disabled() {
        SysConfigRow row = configs.selectById(CONFIG_KEY);
        return row == null ? Set.of() : Collections.unmodifiableSet(parse(row.configValue));
    }

    @Override
    @Transactional
    public Change setDisabled(String packageCode, boolean disabled, long operatorId) {
        SysConfigRow row = configs.selectById(CONFIG_KEY);
        if (row == null) {
            throw new BizException(ConfigError.CONFIG_KEY_NOT_FOUND);
        }
        int version = row.version == null ? 0 : row.version;
        Set<String> before = parse(row.configValue);
        Set<String> after = new TreeSet<>(before);
        if (disabled) {
            after.add(packageCode);
        } else {
            after.remove(packageCode);
        }
        if (after.equals(before)) {
            return new Change(packageCode, Set.copyOf(before), Set.copyOf(after), version);
        }
        int n = configs.update(
                null,
                new UpdateWrapper<SysConfigRow>()
                        .set("config_value", String.join(",", after))
                        .set("updated_by", operatorId)
                        .set("updated_at", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                        .setSql("version = version + 1")
                        .eq("config_key", CONFIG_KEY)
                        .eq("version", version));
        if (n == 0) {
            throw new BizException(ConfigError.CONFIG_VERSION_CONFLICT);
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sysConfig.invalidateEverywhere();
                }
            });
        } else {
            sysConfig.invalidateEverywhere();
        }
        log.info("SPI package {} {} by staff {}", packageCode, disabled ? "disabled" : "enabled", operatorId);
        return new Change(packageCode, Set.copyOf(before), Set.copyOf(after), version + 1);
    }
}
