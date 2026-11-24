package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_publish_request（单行 id=1）：站点发布去抖标记。 */
@Repository
public class PublishRequestRepository {

    private final JdbcClient jdbc;

    public PublishRequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** operatorId 为空 = 系统触发。dirty = 1；dirty_since 只在此前不是脏时设置（保留最早一次变更时间）。MySQL 同一语句里按列出的顺序取值，所以 dirty_since 要写在 dirty 前面。 */
    public void markDirty(Long operatorId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_publish_request SET dirty_since = IF(dirty = 1, dirty_since, ?), dirty = 1,"
                        + " requested_by = ?, updated_at = ? WHERE id = 1")
                .params(now, operatorId, now)
                .update();
    }
}
