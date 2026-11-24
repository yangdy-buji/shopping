package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_category 与 b2b_category_rel 的读写（JdbcClient）。JSON 列用 JSON 文本，时间 UTC。 */
@Repository
public class CategoryRepository {

    private static final String COLS =
            "id, slug, name, intro, cover_key, cover_alt, sort, enabled, version, updated_at";

    private final JdbcClient jdbc;

    public CategoryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record CategoryRow(
            long id,
            String slug,
            String name,
            String intro,
            String coverKey,
            String coverAlt,
            int sort,
            boolean enabled,
            int version,
            LocalDateTime updatedAt) {}

    public record RelRow(long b2bCategoryId, long categoryId) {}

    /** slug 重复由唯一键抛 DuplicateKeyException。 */
    public void insert(
            long id,
            String slug,
            String name,
            String intro,
            String coverKey,
            String coverAlt,
            int sort,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO b2b_category (id, slug, name, intro, cover_key, cover_alt, sort, enabled, version,"
                                + " created_by, updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 1, 0, ?, ?, ?, ?)")
                .params(id, slug, name, intro, coverKey, coverAlt, sort, operatorId, operatorId, now, now)
                .update();
    }

    /** 条件更新：版本不符返回 0。slug 重复由唯一键抛 DuplicateKeyException。 */
    public int update(
            long id,
            int expectedVersion,
            String slug,
            String name,
            String intro,
            String coverKey,
            String coverAlt,
            int sort,
            long operatorId,
            LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_category SET slug = ?, name = ?, intro = ?, cover_key = ?, cover_alt = ?, sort = ?,"
                        + " updated_by = ?, version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(slug, name, intro, coverKey, coverAlt, sort, operatorId, now, id, expectedVersion)
                .update();
    }

    public int setEnabled(long id, int expectedVersion, boolean enabled, long operatorId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_category SET enabled = ?, updated_by = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ?")
                .params(enabled ? 1 : 0, operatorId, now, id, expectedVersion)
                .update();
    }

    public Optional<CategoryRow> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_category WHERE id = ?")
                .param(id)
                .query(CategoryRow.class)
                .optional();
    }

    /** 锁住类目行并读到最新已提交的值（须在事务内；发布、保存展示内容与停用类目串行）。 */
    public Optional<CategoryRow> findForUpdate(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_category WHERE id = ? FOR UPDATE")
                .param(id)
                .query(CategoryRow.class)
                .optional();
    }

    public List<CategoryRow> list() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_category ORDER BY sort, id")
                .query(CategoryRow.class)
                .list();
    }

    public void replaceRels(long b2bCategoryId, List<Long> categoryIds, LocalDateTime now) {
        jdbc.sql("DELETE FROM b2b_category_rel WHERE b2b_category_id = ?")
                .param(b2bCategoryId)
                .update();
        for (Long cid : categoryIds) {
            jdbc.sql("INSERT INTO b2b_category_rel (b2b_category_id, category_id, created_at) VALUES (?, ?, ?)")
                    .params(b2bCategoryId, cid, now)
                    .update();
        }
    }

    public List<RelRow> allRels() {
        return jdbc.sql(
                        "SELECT b2b_category_id, category_id FROM b2b_category_rel ORDER BY b2b_category_id, category_id")
                .query(RelRow.class)
                .list();
    }

    public List<Long> relsOf(long b2bCategoryId) {
        return jdbc.sql("SELECT category_id FROM b2b_category_rel WHERE b2b_category_id = ? ORDER BY category_id")
                .param(b2bCategoryId)
                .query(Long.class)
                .list();
    }

    /** 绑定的叶子类目，当前读（调用方已锁类目行，绑定的修改也先锁它）：不受事务快照影响。 */
    public List<Long> relsOfCurrent(long b2bCategoryId) {
        return jdbc.sql("SELECT category_id FROM b2b_category_rel WHERE b2b_category_id = ? FOR SHARE")
                .param(b2bCategoryId)
                .query(Long.class)
                .list();
    }

    /** 当前读（调用方已锁类目行）：不受事务快照影响；正在发布的事务先锁类目行，已与调用方串行。 */
    public long publishedListingCount(long b2bCategoryId) {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_listing WHERE category_id = ? AND status = 'PUBLISHED' FOR SHARE")
                .param(b2bCategoryId)
                .query(Long.class)
                .single();
    }
}
