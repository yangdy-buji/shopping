package com.yuanyuan.app.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.mysql.MySQLContainer;

/** worker id 租约的真实 SQL（MySQL 8.4 + Flyway 迁移）：抢占、续约、被抢走后停止发号、释放、耗尽。 */
class WorkerIdLeaseIntegrationTest {

    static MySQLContainer mysql = new MySQLContainer("mysql:8.4").withDatabaseName("shop");
    static HikariDataSource ds;
    static JdbcClient jdbc;

    @BeforeAll
    static void start() {
        mysql.start();
        ds = new HikariDataSource();
        ds.setJdbcUrl(mysql.getJdbcUrl());
        ds.setUsername(mysql.getUsername());
        ds.setPassword(mysql.getPassword());
        Flyway.configure()
                .dataSource(ds)
                .locations("filesystem:../db/migration")
                .load()
                .migrate();
        jdbc = JdbcClient.create(ds);
    }

    @AfterAll
    static void stop() {
        ds.close();
        mysql.stop();
    }

    @BeforeEach
    void resetLeases() {
        jdbc.sql("UPDATE id_worker_lease SET instance_id = '', lease_until = '1970-01-01', acquired_at = NULL")
                .update();
    }

    private static WorkerIdLease lease(String instance) {
        return new WorkerIdLease(jdbc, instance, Duration.ofMinutes(10));
    }

    private static LeasedIdGenerator generator(WorkerIdLease lease, AtomicLong clock) {
        return new LeasedIdGenerator(
                lease, Duration.ofMinutes(1).toNanos(), Duration.ofMinutes(9).toNanos(), clock::get);
    }

    @Test
    void migrationSeeds1024WorkerIds() {
        assertThat(jdbc.sql("SELECT COUNT(*) FROM id_worker_lease")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1024);
        assertThat(jdbc.sql("SELECT MAX(worker_id) FROM id_worker_lease")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1023);
    }

    @Test
    void twoInstancesGetDifferentWorkerIdsAndUniqueIds() {
        AtomicLong clock = new AtomicLong();
        LeasedIdGenerator a = generator(lease("a"), clock);
        LeasedIdGenerator b = generator(lease("b"), clock);
        a.acquire();
        b.acquire();
        assertThat(a.workerId()).isNotEqualTo(b.workerId());

        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 5000; i++) {
            ids.add(a.nextId());
            ids.add(b.nextId());
        }
        assertThat(ids).hasSize(10000);
    }

    @Test
    void stopsIssuingIdsWhenLeaseIsTakenOver() {
        AtomicLong clock = new AtomicLong();
        LeasedIdGenerator a = generator(lease("a"), clock);
        a.acquire();
        // 模拟：实例 a 停顿太久，租约过期后被 b 抢走
        jdbc.sql("UPDATE id_worker_lease SET instance_id = 'b' WHERE worker_id = :w")
                .param("w", a.workerId())
                .update();

        a.renew();

        assertThatThrownBy(a::nextId).hasMessageContaining("taken over");
        assertThat(a.health().getStatus().getCode()).isEqualTo("DOWN");
    }

    @Test
    void releasedLeaseIsReusedOnlyAfterOlderExpiredOnes() {
        AtomicLong clock = new AtomicLong();
        LeasedIdGenerator a = generator(lease("a"), clock);
        a.acquire();
        int released = a.workerId();
        a.release();

        LeasedIdGenerator b = generator(lease("b"), clock);
        b.acquire();
        assertThat(b.workerId()).as("刚释放的 id 排在最后复用").isNotEqualTo(released);
    }

    @Test
    void failsWhenAllWorkerIdsAreHeld() {
        jdbc.sql(
                        "UPDATE id_worker_lease SET instance_id = 'other', lease_until = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 10 MINUTE)")
                .update();
        LeasedIdGenerator a = generator(lease("a"), new AtomicLong());
        assertThatThrownBy(a::acquire).hasMessageContaining("no free worker id");
    }

    @Test
    void renewExtendsLeaseInDatabase() {
        LeasedIdGenerator a = generator(lease("a"), new AtomicLong());
        a.acquire();
        jdbc.sql(
                        "UPDATE id_worker_lease SET lease_until = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE worker_id = :w")
                .param("w", a.workerId())
                .update();
        a.renew();
        Integer remainingSeconds = jdbc.sql(
                        "SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(3), lease_until) FROM id_worker_lease WHERE worker_id = :w")
                .param("w", a.workerId())
                .query(Integer.class)
                .single();
        assertThat(remainingSeconds).isGreaterThan(500);
    }
}
