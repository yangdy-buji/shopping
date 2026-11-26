package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_redirect：站点跳转（301）。kind AUTO = 商品下架时自动写，MANUAL = 后台手工（b2b-#42）。 */
@Repository
public class RedirectRepository {

    public record RedirectRow(String fromPath, String toPath) {}

    public record RedirectEntry(
            long id,
            String fromPath,
            String toPath,
            String kind,
            long createdBy,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    private static final String COLS = "id, from_path, to_path, kind, created_by, created_at, updated_at";

    private final JdbcClient jdbc;

    public RedirectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 快照用。 */
    public List<RedirectRow> list() {
        return jdbc.sql("SELECT from_path, to_path FROM b2b_redirect ORDER BY from_path")
                .query(RedirectRow.class)
                .list();
    }

    public List<RedirectEntry> entries() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_redirect ORDER BY from_path")
                .query(RedirectEntry.class)
                .list();
    }

    /**
     * 锁住整张表（全部行与间隙，挡住并发插入）并读最新已提交的值：写跳转前先调，判链、判环、判上限与写入串行。
     * 加锁顺序：展示内容行 → 跳转表 → 发布标记。
     */
    public List<RedirectEntry> lockAll() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_redirect ORDER BY id FOR UPDATE")
                .query(RedirectEntry.class)
                .list();
    }

    public void insert(long id, String from, String to, String kind, long operatorId, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_redirect (id, from_path, to_path, kind, created_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(id, from, to, kind, operatorId, now, now)
                .update();
    }

    /** 改落点；auto 为 true 时同时记为自动写（下架覆盖了同一来源）。 */
    public void retarget(long id, String to, boolean auto, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_redirect SET to_path = ?, kind = IF(?, 'AUTO', kind), updated_at = ? WHERE id = ?")
                .params(to, auto, now, id)
                .update();
    }

    public int delete(long id) {
        return jdbc.sql("DELETE FROM b2b_redirect WHERE id = ?").param(id).update();
    }

    public int deleteByFrom(Collection<String> fromPaths) {
        if (fromPaths.isEmpty()) {
            return 0;
        }
        return jdbc.sql("DELETE FROM b2b_redirect WHERE from_path IN (:paths)")
                .param("paths", fromPaths)
                .update();
    }
}
