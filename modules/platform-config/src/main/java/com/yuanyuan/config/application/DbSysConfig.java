package com.yuanyuan.config.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.config.infrastructure.SysConfigMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 运行参数读取：全表加载到进程内，30 秒刷新一次（参数量小，一期不按键加载）。 */
@Service
public class DbSysConfig implements SysConfig {

    static final Duration TTL = Duration.ofSeconds(30);

    private final RefreshingSnapshot<Map<String, String>> snapshot;

    @Autowired
    public DbSysConfig(SysConfigMapper mapper) {
        this(mapper, Clock.systemUTC());
    }

    DbSysConfig(SysConfigMapper mapper, Clock clock) {
        this.snapshot = new RefreshingSnapshot<>(
                () -> mapper.selectList(null).stream()
                        .collect(Collectors.toUnmodifiableMap(r -> r.configKey, r -> r.configValue)),
                TTL,
                clock,
                Map.of());
    }

    @Override
    public Optional<String> get(String key) {
        return Optional.ofNullable(snapshot.get().get(key));
    }

    /** 管理后台修改后调用，使本实例立即生效（其他实例最迟 30 秒）。 */
    public void invalidate() {
        snapshot.invalidate();
    }
}
