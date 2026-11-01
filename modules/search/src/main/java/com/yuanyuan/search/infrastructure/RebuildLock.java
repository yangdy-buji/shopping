package com.yuanyuan.search.infrastructure;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 全量重建的互斥锁（shedlock 表，锁名 search.rebuild-index）：定时任务（worker）与管理后台触发（web）用同一把锁。
 * 应用的 LockProvider bean 只在 worker 角色存在，这里自建一个不注册为 bean 的 provider，web 角色也能拿锁。
 */
public class RebuildLock {

    public static final String NAME = "search.rebuild-index";

    private final LockProvider provider;
    private final Duration atMost;

    public RebuildLock(DataSource dataSource, Duration atMost) {
        this.provider = new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
        this.atMost = atMost;
    }

    public Optional<SimpleLock> tryAcquire() {
        return provider.lock(new LockConfiguration(Instant.now(), NAME, atMost, Duration.ZERO));
    }
}
