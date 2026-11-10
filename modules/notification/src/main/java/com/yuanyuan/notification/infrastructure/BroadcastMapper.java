package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 分批告知进度（表 notification_broadcast，变更 iteration-5 #525）。 */
@Mapper
public interface BroadcastMapper {

    class Row {
        public Long id;
        public String eventId;
        public String templateCode;
        public String slug;
        public Integer versionNo;
        public LocalDateTime effectiveAt;
        public String status;
        public Long cursorId;
        public Integer sentCount;
        public Integer failedCount;
        public Integer version;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;

        public Row() {}

        public Row(
                String eventId,
                String templateCode,
                String slug,
                int versionNo,
                LocalDateTime effectiveAt,
                String status,
                LocalDateTime now) {
            this.eventId = eventId;
            this.templateCode = templateCode;
            this.slug = slug;
            this.versionNo = versionNo;
            this.effectiveAt = effectiveAt;
            this.status = status;
            this.createdAt = now;
            this.updatedAt = now;
        }
    }

    @Insert("""
            INSERT IGNORE INTO notification_broadcast
              (event_id, template_code, slug, version_no, effective_at, status, cursor_id, sent_count, failed_count, version, created_at, updated_at)
            VALUES (#{eventId}, #{templateCode}, #{slug}, #{versionNo}, #{effectiveAt}, #{status}, 0, 0, 0, 0, #{createdAt}, #{updatedAt})""")
    int insertIgnore(Row row);

    @Select("SELECT * FROM notification_broadcast WHERE status = 'RUNNING' ORDER BY id LIMIT 1")
    Row oldestRunning();

    @Update("""
            UPDATE notification_broadcast
               SET cursor_id = #{cursor}, sent_count = sent_count + #{sent}, failed_count = failed_count + #{failed},
                   status = #{status}, version = version + 1, updated_at = #{now}
             WHERE id = #{id} AND version = #{expected}""")
    int advance(
            @Param("id") long id,
            @Param("cursor") long cursor,
            @Param("sent") int sent,
            @Param("failed") int failed,
            @Param("status") String status,
            @Param("expected") int expected,
            @Param("now") LocalDateTime now);

    @Select("SELECT * FROM notification_broadcast ORDER BY id DESC LIMIT #{limit}")
    List<Row> recent(@Param("limit") int limit);
}
