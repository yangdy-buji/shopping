package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * b2b_publish_request（单行 id=1）：站点发布去抖标记与变更计数。发布的建行与收尾都先锁这一行，互相串行
 * （加锁顺序：类目行 → 展示内容行 → 本行 → 发布记录行）。
 */
@Repository
public class PublishRequestRepository {

    private static final String COLS = "dirty, dirty_since, requested_by, updated_at, generation";

    /** @param generation 每次内容变更加一；发布成功后只有计数没变才清 dirty，期间的修改不会丢 */
    public record RequestRow(
            boolean dirty, LocalDateTime dirtySince, Long requestedBy, LocalDateTime updatedAt, long generation) {}

    private final JdbcClient jdbc;

    public PublishRequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** operatorId 为空 = 系统触发。dirty = 1；dirty_since 只在此前不是脏时设置（保留最早一次变更时间）。MySQL 同一语句里按列出的顺序取值，所以 dirty_since 要写在 dirty 前面。 */
    public void markDirty(Long operatorId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_publish_request SET dirty_since = IF(dirty = 1, dirty_since, ?), dirty = 1,"
                        + " requested_by = ?, generation = generation + 1, updated_at = ? WHERE id = 1")
                .params(now, operatorId, now)
                .update();
    }

    public RequestRow get() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_request WHERE id = 1")
                .query(RequestRow.class)
                .single();
    }

    /** SELECT … FOR UPDATE（须在事务内）。 */
    public RequestRow lock() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_request WHERE id = 1 FOR UPDATE")
                .query(RequestRow.class)
                .single();
    }

    /** 比较并清除：构建读取之后又有修改（计数变了）就不清，返回 0。不动 updated_at（它是最后一次变更时间）。 */
    public int clearDirty(long generation) {
        return jdbc.sql("UPDATE b2b_publish_request SET dirty = 0, dirty_since = NULL"
                        + " WHERE id = 1 AND generation = ?")
                .param(generation)
                .update();
    }
}
