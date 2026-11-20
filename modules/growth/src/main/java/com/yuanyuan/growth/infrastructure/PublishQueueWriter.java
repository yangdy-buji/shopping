package com.yuanyuan.growth.infrastructure;

import java.time.LocalDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 发布队列 grw_publish_task 的唯一写入器（平台 SPI 计划 G2 步骤 6，主计划验收「未审核的帖子不能进入发布队列」）。
 *
 * <p>写入条件在 SQL 里：变体所属帖子须为 APPROVED / SCHEDULED 且有审核人，否则影响 0 行（调用方报 GRW_NOT_APPROVED）。
 * 同一变体只有一行任务：再次写入（改排期、撤出后重新审核通过）改到期时间并置回 PENDING，执行中与已完成的不动。
 * ArchUnit 规则限定只有审核服务（PostReviewService）能调用本类。
 */
@Repository
public class PublishQueueWriter {

    private final JdbcClient jdbc;

    public PublishQueueWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return 写入或更新的行数（0 = 帖子未审核通过或变体不存在） */
    public int enqueue(long taskId, long variantId, LocalDateTime dueAt, String mode, LocalDateTime now) {
        return jdbc.sql(
                        "INSERT INTO grw_publish_task (id, variant_id, post_id, account_id, due_at, mode, status, attempt,"
                                + " approved_by, post_version, created_at, updated_at)"
                                + " SELECT ?, v.id, v.post_id, v.account_id, ?, ?, 'PENDING', 0, p.approved_by, p.version, ?, ?"
                                + " FROM grw_post_variant v JOIN grw_post p ON p.id = v.post_id"
                                + " WHERE v.id = ? AND p.status IN ('APPROVED','SCHEDULED') AND p.approved_by IS NOT NULL"
                                + " ON DUPLICATE KEY UPDATE"
                                + " due_at = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.due_at, VALUES(due_at)),"
                                + " mode = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.mode, VALUES(mode)),"
                                + " account_id = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.account_id, VALUES(account_id)),"
                                + " approved_by = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.approved_by, VALUES(approved_by)),"
                                + " post_version = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.post_version, VALUES(post_version)),"
                                + " attempt = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.attempt, 0),"
                                + " status = IF(grw_publish_task.status IN ('RUNNING','DONE'), grw_publish_task.status, 'PENDING'),"
                                + " updated_at = VALUES(updated_at)")
                .params(taskId, dueAt, mode, now, now, variantId)
                .update();
    }
}
