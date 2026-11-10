package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 审计日志按类留存（变更 iteration-5 #547）：一般操作 1 年、资金类与未分类 7 年；操作人或工单在法律保留中的跳过。真实 MySQL（DELETE … NOT EXISTS … LIMIT）。
 * 任务 bean 只在 worker，这里在同一个包里直接建实例调用。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class AuditRetentionIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }
    }

    @Autowired
    JdbcClient jdbc;

    static final Instant NOW = Instant.parse("2034-01-01T00:00:00Z");

    private void log(long id, String action, long accountId, String targetType, String targetId, int daysAgo) {
        jdbc.sql("""
                INSERT INTO operation_log (id, account_type, account_id, action, target_type, target_id, created_at)
                VALUES (:id, 'ADMIN', :acc, :action, :tt, :tid, :at)""")
                .param("id", id)
                .param("acc", accountId)
                .param("action", action)
                .param("tt", targetType)
                .param("tid", targetId)
                .param("at", LocalDateTime.ofInstant(NOW.minusSeconds(86400L * daysAgo), ZoneOffset.UTC))
                .update();
    }

    private boolean exists(long id) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE id = :id")
                        .param("id", id)
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Test
    void generalActionsGoAfterOneYearFinancialAfterSevenHeldNever() {
        log(9001, "cms:page:publish", 1, "CMS_PAGE", "1", 400); // 一般，满 1 年 → 删
        log(9002, "cms:page:publish", 1, "CMS_PAGE", "1", 300); // 一般，未满 → 留
        log(9003, "payment:refund:retry", 1, "REFUND", "R1", 400); // 资金，未满 7 年 → 留
        log(9004, "payment:refund:retry", 1, "REFUND", "R1", 365 * 7 + 10); // 资金，满 7 年 → 删
        log(9005, "brand-new:thing", 1, "X", "1", 400); // 未分类按 7 年 → 留
        log(9006, "cs:case:view", 1, "CASE", "C-HELD", 400); // 工单法律保留 → 留
        log(9007, "cms:page:draft", 77, "CMS_PAGE", "1", 400); // 操作人法律保留 → 留
        jdbc.sql("""
                INSERT INTO legal_hold (id, hold_no, scope_type, scope_id, reason, created_by, created_at)
                VALUES (99001, 'LH99001', 'CASE', 'C-HELD', 'litigation', 1, UTC_TIMESTAMP(3)),
                       (99002, 'LH99002', 'USER', '77', 'litigation', 1, UTC_TIMESTAMP(3))""").update();

        int n = new AuditRetentionJob(jdbc, null, java.time.Clock.fixed(NOW, ZoneOffset.UTC)).purgeAsOf(NOW);

        assertThat(n).isEqualTo(2);
        assertThat(exists(9001)).isFalse();
        assertThat(exists(9002)).isTrue();
        assertThat(exists(9003)).isTrue();
        assertThat(exists(9004)).isFalse();
        assertThat(exists(9005)).isTrue();
        assertThat(exists(9006)).isTrue();
        assertThat(exists(9007)).isTrue();
        // 解除保留后下一轮删
        jdbc.sql("UPDATE legal_hold SET released_at = UTC_TIMESTAMP(3) WHERE id = 99001")
                .update();
        new AuditRetentionJob(jdbc, null, java.time.Clock.fixed(NOW, ZoneOffset.UTC)).purgeAsOf(NOW);
        assertThat(exists(9006)).isFalse();
    }
}
