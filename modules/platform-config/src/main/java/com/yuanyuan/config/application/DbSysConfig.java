package com.yuanyuan.config.application;

import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.config.infrastructure.SysConfigMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 运行参数读取：全表加载到进程内，30 秒刷新一次（参数量小，一期不按键加载）。
 *
 * <p>多实例：后台保存后经 {@link LocalCacheInvalidation} 广播（主题 {@link #TOPIC}），各实例收到即失效本实例快照、下一次读取重载；
 * 广播丢失（Redis 不可用）时退回 30 秒刷新（review 2026-12-19 P-04）。
 */
@Service
public class DbSysConfig implements SysConfig {

    static final Duration TTL = Duration.ofSeconds(30);
    /** 失效广播主题（Redis 频道 shop:cache-evict:sys-config）。 */
    static final String TOPIC = "sys-config";

    private final RefreshingSnapshot<Map<String, String>> snapshot;
    private final LocalCacheInvalidation invalidation;

    @Autowired
    public DbSysConfig(SysConfigMapper mapper, LocalCacheInvalidation invalidation) {
        this(mapper, Clock.systemUTC(), invalidation);
    }

    DbSysConfig(SysConfigMapper mapper, Clock clock) {
        this(mapper, clock, null);
    }

    DbSysConfig(SysConfigMapper mapper, Clock clock, LocalCacheInvalidation invalidation) {
        this.snapshot = new RefreshingSnapshot<>(
                () -> mapper.selectList(null).stream()
                        .collect(Collectors.toUnmodifiableMap(r -> r.configKey, r -> r.configValue)),
                TTL,
                clock,
                Map.of());
        this.invalidation = invalidation;
        if (invalidation != null) {
            invalidation.subscribe(TOPIC, payload -> snapshot.invalidate());
        }
    }

    @Override
    public Optional<String> get(String key) {
        return Optional.ofNullable(snapshot.get().get(key));
    }

    /** 只失效本实例的快照（下一次读取重载）；不广播。 */
    public void invalidate() {
        snapshot.invalidate();
    }

    /** 管理后台修改后调用：本实例立即失效，并广播给其他实例（发布失败只记日志，其他实例最迟 30 秒刷新）。 */
    public void invalidateEverywhere() {
        snapshot.invalidate();
        if (invalidation != null) {
            invalidation.broadcast(TOPIC, RefreshingSnapshot.INVALIDATE_ALL);
        }
    }
}
