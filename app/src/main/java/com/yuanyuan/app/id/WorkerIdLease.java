package com.yuanyuan.app.id;

import java.time.Duration;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 雪花 id 的 worker id 租约（表 id_worker_lease，归 infra）。时间一律用数据库时间，不受实例时钟漂移影响。
 * 只负责 SQL；续约节奏与失效判定在 {@link LeasedIdGenerator}。
 */
class WorkerIdLease {

    static final int MAX_WORKER_ID = 1023;

    private final JdbcClient jdbc;
    private final String instanceId;
    private final Duration leaseDuration;

    WorkerIdLease(JdbcClient jdbc, String instanceId, Duration leaseDuration) {
        this.jdbc = jdbc;
        this.instanceId = instanceId;
        this.leaseDuration = leaseDuration;
    }

    String instanceId() {
        return instanceId;
    }

    /** 抢一个已过期的租约；优先过期最久的（刚停掉的实例的 id 最后才复用）。没有空闲 id 时返回空。 */
    Optional<Integer> acquire() {
        int updated = jdbc.sql("""
                        UPDATE id_worker_lease
                           SET instance_id = :instance,
                               lease_until = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL :seconds SECOND),
                               acquired_at = UTC_TIMESTAMP(3),
                               version = version + 1
                         WHERE lease_until < UTC_TIMESTAMP(3)
                         ORDER BY lease_until, worker_id
                         LIMIT 1""")
                .param("instance", instanceId)
                .param("seconds", leaseDuration.toSeconds())
                .update();
        if (updated == 0) {
            return Optional.empty();
        }
        return jdbc.sql(
                        "SELECT worker_id FROM id_worker_lease WHERE instance_id = :instance AND lease_until > UTC_TIMESTAMP(3)")
                .param("instance", instanceId)
                .query(Integer.class)
                .optional();
    }

    /** 续约；返回 false 表示租约已不属于本实例（已过期并被他人抢走）。 */
    boolean renew(int workerId) {
        return jdbc.sql("""
                        UPDATE id_worker_lease
                           SET lease_until = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL :seconds SECOND),
                               version = version + 1
                         WHERE worker_id = :worker AND instance_id = :instance""")
                        .param("seconds", leaseDuration.toSeconds())
                        .param("worker", workerId)
                        .param("instance", instanceId)
                        .update()
                == 1;
    }

    /** 停机释放：租约立即过期，但因为按过期时间排序，会排在最后被复用。 */
    void release(int workerId) {
        jdbc.sql("""
                        UPDATE id_worker_lease
                           SET lease_until = UTC_TIMESTAMP(3), version = version + 1
                         WHERE worker_id = :worker AND instance_id = :instance""").param("worker", workerId).param("instance", instanceId).update();
    }
}
