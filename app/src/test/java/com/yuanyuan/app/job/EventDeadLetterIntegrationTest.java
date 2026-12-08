package com.yuanyuan.app.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.event.EventDeadLetterStore;
import com.yuanyuan.common.event.EventDeadLetterStore.DeadLetter;
import com.yuanyuan.common.event.EventDeadLetterStore.RequeueOutcome;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 事件死信（变更 iteration-5 #822，MySQL + Redis）：尝试次数到上限的未完成登记被移到 event_publication_dead、不在 EVENT_PUBLICATION；
 * 没到上限的、正在投递的不动；重投放回登记表（尝试次数 0、状态 FAILED），死信行保留并记重投次数，重复重投不重复插入；
 * 重投后再次被放弃更新同一行；已完成登记与已重投痕迹按批清理。
 * 补投任务只在 worker 角色，这里按同一类经 createBean 创建后直接调用（不跑真正的补投：测试登记的监听器不存在）。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(EventDeadLetterIntegrationTest.Infra.class)
class EventDeadLetterIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    EventDeadLetterStore store;

    @Autowired
    AutowireCapableBeanFactory beans;

    @Autowired
    com.yuanyuan.payment.infrastructure.ChannelEventMapper channelEvents;

    @Autowired
    com.yuanyuan.supply.infrastructure.InboxRepository supplyInbox;

    private String insert(int attempts, String status, String lastResubmission, String completion) {
        String id = UUID.randomUUID().toString();
        jdbc.sql("INSERT INTO EVENT_PUBLICATION (id, listener_id, event_type, serialized_event, publication_date,"
                        + " completion_date, status, completion_attempts, last_resubmission_date)"
                        + " VALUES (:id, 'com.example.Probe.on(com.example.ProbeEvent)', 'com.example.ProbeEvent',"
                        + " '{\"probe\":true}', NOW(6) - INTERVAL 2 DAY, " + completion + ", :status, :attempts, "
                        + lastResubmission + ")")
                .param("id", id)
                .param("status", status)
                .param("attempts", attempts)
                .update();
        return id;
    }

    private long inRegistry(String id) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE id = ?")
                .param(id)
                .query(Long.class)
                .single();
    }

    private Map<String, Object> deadRow(String id) {
        List<Map<String, Object>> rows = jdbc.sql("SELECT * FROM event_publication_dead WHERE id = ?")
                .param(id)
                .query()
                .listOfRows();
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Test
    void exhaustedPublicationsMoveToDeadLettersAndCanBeRequeued() {
        EventPublicationMaintenanceJob job = beans.createBean(EventPublicationMaintenanceJob.class);
        String exhausted = insert(30, "FAILED", "NOW(6) - INTERVAL 2 HOUR", "NULL");
        String belowLimit = insert(29, "FAILED", "NOW(6) - INTERVAL 2 HOUR", "NULL");
        String inFlight = insert(31, "PROCESSING", "NOW(6)", "NULL");
        String completed = insert(35, "COMPLETED", "NOW(6) - INTERVAL 2 HOUR", "NOW(6)");
        // 事件正文超过 4000 字符（登记表是 MEDIUMTEXT）：也要移得进死信表，否则整批回滚、每分钟重复失败
        String large = insert(30, "FAILED", "NOW(6) - INTERVAL 2 HOUR", "NULL");
        String body = "{\"probe\":\"" + "x".repeat(6000) + "\"}";
        jdbc.sql("UPDATE EVENT_PUBLICATION SET serialized_event = ? WHERE id = ?")
                .params(body, large)
                .update();
        long pendingBefore = store.countPending();

        assertThat(job.giveUpExhausted()).isGreaterThanOrEqualTo(2);
        assertThat(inRegistry(large)).isZero();
        assertThat(deadRow(large).get("serialized_event")).isEqualTo(body);
        assertThat(store.requeue(large)).isEqualTo(RequeueOutcome.REQUEUED);
        jdbc.sql("DELETE FROM EVENT_PUBLICATION WHERE id = ?").param(large).update();

        // 到上限的：在死信表、不在登记表
        assertThat(inRegistry(exhausted)).isZero();
        Map<String, Object> dead = deadRow(exhausted);
        assertThat(dead).isNotNull();
        assertThat(dead.get("completion_attempts")).isEqualTo(30);
        assertThat(dead.get("serialized_event")).isEqualTo("{\"probe\":true}");
        assertThat(dead.get("requeued_count")).isEqualTo(0);
        assertThat(dead.get("requeued_at")).isNull();
        assertThat(dead.get("dead_at")).isNotNull();
        // 没到上限、正在投递、已完成的不动
        assertThat(inRegistry(belowLimit)).isEqualTo(1);
        assertThat(inRegistry(inFlight)).isEqualTo(1);
        assertThat(inRegistry(completed)).isEqualTo(1);
        assertThat(deadRow(belowLimit)).isNull();
        assertThat(deadRow(inFlight)).isNull();
        assertThat(store.countPending()).isEqualTo(pendingBefore + 1);
        // 再跑一轮不重复
        job.giveUpExhausted();
        assertThat(store.countPending()).isEqualTo(pendingBefore + 1);

        // 列表：最近被放弃的在前，带监听器与事件类型
        DeadLetter listed = store.list(new PageQuery(1, 100)).items().stream()
                .filter(d -> d.id().equals(exhausted))
                .findFirst()
                .orElseThrow();
        assertThat(listed.listenerId()).isEqualTo("com.example.Probe.on(com.example.ProbeEvent)");
        assertThat(listed.eventType()).isEqualTo("com.example.ProbeEvent");
        assertThat(listed.attempts()).isEqualTo(30);
        assertThat(listed.deadAt()).isNotNull();
        assertThat(listed.requeuedAt()).isNull();

        // 重投：回到登记表，尝试次数 0、状态 FAILED、最近补投时间为空；死信行保留并记次数
        assertThat(store.requeue(exhausted)).isEqualTo(RequeueOutcome.REQUEUED);
        Map<String, Object> back = jdbc.sql("SELECT * FROM EVENT_PUBLICATION WHERE id = ?")
                .param(exhausted)
                .query()
                .singleRow();
        assertThat(back.get("completion_attempts")).isEqualTo(0);
        assertThat(back.get("status")).isEqualTo("FAILED");
        assertThat(back.get("last_resubmission_date")).isNull();
        assertThat(back.get("completion_date")).isNull();
        assertThat(back.get("serialized_event")).isEqualTo("{\"probe\":true}");
        dead = deadRow(exhausted);
        assertThat(dead.get("requeued_count")).isEqualTo(1);
        assertThat(dead.get("requeued_at")).isNotNull();
        assertThat(store.countPending()).isEqualTo(pendingBefore);
        // 重复重投、不存在的 id
        assertThat(store.requeue(exhausted)).isEqualTo(RequeueOutcome.ALREADY_REQUEUED);
        assertThat(inRegistry(exhausted)).isEqualTo(1);
        assertThat(store.requeue(UUID.randomUUID().toString())).isEqualTo(RequeueOutcome.NOT_FOUND);

        // 重投后又失败到上限：更新同一行，回到待处理，重投次数保留
        jdbc.sql("UPDATE EVENT_PUBLICATION SET completion_attempts = 30 WHERE id = ?")
                .param(exhausted)
                .update();
        job.giveUpExhausted();
        assertThat(inRegistry(exhausted)).isZero();
        dead = deadRow(exhausted);
        assertThat(dead.get("requeued_count")).isEqualTo(1);
        assertThat(dead.get("requeued_at")).isNull();
        assertThat(store.countPending()).isEqualTo(pendingBefore + 1);
    }

    @Test
    void completedPublicationsAndRequeuedTracesArePurgedInBatches() {
        String marker = "purge-" + UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            jdbc.sql("INSERT INTO EVENT_PUBLICATION (id, listener_id, event_type, serialized_event, publication_date,"
                            + " completion_date, status, completion_attempts)"
                            + " VALUES (:id, :marker, 'com.example.ProbeEvent', '{}', NOW(6) - INTERVAL 9 DAY,"
                            + " NOW(6) - INTERVAL 8 DAY, 'COMPLETED', 0)")
                    .param("id", UUID.randomUUID().toString())
                    .param("marker", marker)
                    .update();
        }
        String recent = insert(0, "COMPLETED", "NULL", "NOW(6) - INTERVAL 1 DAY");
        String incomplete = insert(3, "FAILED", "NULL", "NULL");

        // 每批 2 条：循环到不足一批
        int deleted = 0;
        int batch;
        do {
            batch = store.purgeCompleted(Duration.ofDays(7), 2);
            assertThat(batch).isLessThanOrEqualTo(2);
            deleted += batch;
        } while (batch == 2);
        assertThat(deleted).isGreaterThanOrEqualTo(5);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE listener_id = ?")
                        .param(marker)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(inRegistry(recent)).isEqualTo(1);
        assertThat(inRegistry(incomplete)).isEqualTo(1);

        // 已重投超过保留期的死信痕迹被删，待处理的与刚重投的保留
        String oldTrace = UUID.randomUUID().toString();
        String pending = UUID.randomUUID().toString();
        String freshTrace = UUID.randomUUID().toString();
        for (String[] row : new String[][] {
            {oldTrace, "UTC_TIMESTAMP(3) - INTERVAL 8 DAY"},
            {pending, "NULL"},
            {freshTrace, "UTC_TIMESTAMP(3)"}
        }) {
            jdbc.sql("INSERT INTO event_publication_dead (id, listener_id, event_type, serialized_event,"
                            + " publication_date, status, completion_attempts, dead_at, requeued_count, requeued_at)"
                            + " VALUES (:id, 'l', 'com.example.ProbeEvent', '{}', NOW(6) - INTERVAL 20 DAY, 'FAILED', 30,"
                            + " UTC_TIMESTAMP(3) - INTERVAL 10 DAY, 1, " + row[1] + ")")
                    .param("id", row[0])
                    .update();
        }
        assertThat(store.purgeRequeued(Duration.ofDays(7), 100)).isGreaterThanOrEqualTo(1);
        assertThat(deadRow(oldTrace)).isNull();
        assertThat(deadRow(pending)).isNotNull();
        assertThat(deadRow(freshTrace)).isNotNull();
    }

    /** 只增不删的技术表到期删除（变更 iteration-5 #842）：只删超过保留期的；渠道事件删已终结的与重试用尽的 FAILED（更长保留），入站消息删已处理的与 FAILED（更长保留）。 */
    @Test
    void technicalTablesArePurgedAfterTheirRetention() {
        jdbc.sql("INSERT INTO consumed_event (event_id, consumer, consumed_at) VALUES"
                        + " ('old-e', 'probe', UTC_TIMESTAMP(3) - INTERVAL 31 DAY),"
                        + " ('new-e', 'probe', UTC_TIMESTAMP(3) - INTERVAL 29 DAY)")
                .update();
        beans.createBean(ConsumedEventRetentionJob.class).run();
        assertThat(jdbc.sql("SELECT event_id FROM consumed_event WHERE consumer = 'probe'")
                        .query(String.class)
                        .list())
                .containsExactly("new-e");

        String[][] events = {
            {"9001", "DONE", "31"}, {"9002", "IGNORED", "31"}, {"9003", "FAILED", "31"},
            {"9004", "AMOUNT_MISMATCH", "31"}, {"9005", "PENDING", "31"}, {"9006", "DONE", "29"},
            {"9007", "FAILED", "91"}
        };
        for (String[] e : events) {
            jdbc.sql("INSERT INTO channel_event (id, provider, event_id, event_type, raw_type, payload, process_status,"
                            + " retry_count, received_at) VALUES (?, 'probe', ?, 'PAYMENT_SUCCEEDED', 'raw', '{}', ?, ?,"
                            + " UTC_TIMESTAMP(3) - INTERVAL " + e[2] + " DAY)")
                    .params(Long.parseLong(e[0]), "evt_" + e[0], e[1], "91".equals(e[2]) ? 10 : 0)
                    .update();
        }
        java.time.LocalDateTime cutoff =
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusDays(30);
        assertThat(channelEvents.deleteSettledBefore(cutoff, 1)).isEqualTo(1);
        assertThat(channelEvents.deleteSettledBefore(cutoff, 100)).isEqualTo(1);
        java.time.LocalDateTime failedCutoff = cutoff.minusDays(60);
        assertThat(channelEvents.deleteExhaustedFailedBefore(failedCutoff, 10, 100))
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT id FROM channel_event WHERE provider = 'probe' ORDER BY id")
                        .query(Long.class)
                        .list())
                .containsExactly(9003L, 9004L, 9005L, 9006L);

        String[][] inbox = {
            {"9101", "PROCESSED", "31"}, {"9102", "FAILED", "31"}, {"9103", "PROCESSED", "29"}, {"9104", "FAILED", "91"}
        };
        for (String[] r : inbox) {
            jdbc.sql("INSERT INTO supply_inbox (id, supplier_id, provider_code, connection_id, dedup_key, payload_size,"
                            + " status, attempt, received_at, processed_at, version) VALUES (?, 1, 'probe', 'probe-conn', ?,"
                            + " 0, ?, 0, UTC_TIMESTAMP(3) - INTERVAL 100 DAY, UTC_TIMESTAMP(3) - INTERVAL " + r[2]
                            + " DAY, 0)")
                    .params(Long.parseLong(r[0]), "k" + r[0], r[1])
                    .update();
        }
        assertThat(supplyInbox.deleteProcessedBefore(cutoff, 100)).isEqualTo(1);
        assertThat(supplyInbox.deleteFailedBefore(failedCutoff, 100)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT id FROM supply_inbox WHERE provider_code = 'probe' ORDER BY id")
                        .query(Long.class)
                        .list())
                .containsExactly(9102L, 9103L);
    }
}
