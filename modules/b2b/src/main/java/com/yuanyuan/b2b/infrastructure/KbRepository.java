package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_kb_article 与 b2b_kb_version 的读写（JdbcClient）。 */
@Repository
public class KbRepository {

    private static final String ARTICLE_COLS =
            "id, code, category, sort, enabled, published_version_id, owner_id, version";
    private static final String VERSION_COLS =
            "id, article_id, version_no, title, body, status, reviewed_by, published_at";

    private final JdbcClient jdbc;

    public KbRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ArticleRow(
            long id,
            String code,
            String category,
            int sort,
            boolean enabled,
            Long publishedVersionId,
            long ownerId,
            int version) {}

    public record VersionRow(
            long id,
            long articleId,
            int versionNo,
            String title,
            String body,
            String status,
            Long reviewedBy,
            LocalDateTime publishedAt) {}

    /** 对外的一篇：启用文章当前指向的已发布版本。 */
    public record PublishedRow(String code, String category, int sort, String title, String body) {}

    public List<PublishedRow> published() {
        return jdbc.sql("SELECT a.code, a.category, a.sort, v.title, v.body FROM b2b_kb_article a"
                        + " JOIN b2b_kb_version v ON v.id = a.published_version_id"
                        + " WHERE a.enabled = 1 AND v.status = 'PUBLISHED' ORDER BY a.sort, a.code")
                .query(PublishedRow.class)
                .list();
    }

    /** code 重复由唯一键抛 DuplicateKeyException。 */
    public void insertArticle(long id, String code, String category, int sort, long operatorId, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_kb_article (id, code, category, sort, enabled, owner_id, version, created_by,"
                        + " updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, 1, ?, 0, ?, ?, ?, ?)")
                .params(id, code, category, sort, operatorId, operatorId, operatorId, now, now)
                .update();
    }

    public void updateArticle(long id, String category, int sort, long operatorId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_kb_article SET category = ?, sort = ?, updated_by = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ?")
                .params(category, sort, operatorId, now, id)
                .update();
    }

    public void setEnabled(long id, boolean enabled, long operatorId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_kb_article SET enabled = ?, updated_by = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ?")
                .params(enabled ? 1 : 0, operatorId, now, id)
                .update();
    }

    /** 只移动指针；旧的已发布版本行不改。 */
    public void setPublishedVersion(long id, long versionId, long operatorId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_kb_article SET published_version_id = ?, updated_by = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ?")
                .params(versionId, operatorId, now, id)
                .update();
    }

    public Optional<ArticleRow> findArticle(long id) {
        return jdbc.sql("SELECT " + ARTICLE_COLS + " FROM b2b_kb_article WHERE id = ?")
                .param(id)
                .query(ArticleRow.class)
                .optional();
    }

    public List<ArticleRow> listArticles(String category) {
        if (category == null) {
            return jdbc.sql("SELECT " + ARTICLE_COLS + " FROM b2b_kb_article ORDER BY sort, id")
                    .query(ArticleRow.class)
                    .list();
        }
        return jdbc.sql("SELECT " + ARTICLE_COLS + " FROM b2b_kb_article WHERE category = ? ORDER BY sort, id")
                .param(category)
                .query(ArticleRow.class)
                .list();
    }

    /** (article_id, version_no) 重复（并发新建下一版）由唯一键抛 DuplicateKeyException。 */
    public void insertVersion(
            long id, long articleId, int versionNo, String title, String body, long operatorId, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_kb_version (id, article_id, version_no, title, body, status, created_by, updated_by,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?)")
                .params(id, articleId, versionNo, title, body, operatorId, operatorId, now, now)
                .update();
    }

    /** 只更新草稿；不是草稿返回 0。 */
    public int updateDraft(long versionId, String title, String body, long operatorId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_kb_version SET title = ?, body = ?, updated_by = ?, updated_at = ?"
                        + " WHERE id = ? AND status = 'DRAFT'")
                .params(title, body, operatorId, now, versionId)
                .update();
    }

    /** 草稿 → 已发布；已不是草稿返回 0。 */
    public int markPublished(long versionId, long operatorId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_kb_version SET status = 'PUBLISHED', reviewed_by = ?, published_at = ?,"
                        + " updated_by = ?, updated_at = ? WHERE id = ? AND status = 'DRAFT'")
                .params(operatorId, now, operatorId, now, versionId)
                .update();
    }

    public Optional<VersionRow> latestVersion(long articleId) {
        return jdbc.sql("SELECT " + VERSION_COLS
                        + " FROM b2b_kb_version WHERE article_id = ? ORDER BY version_no DESC LIMIT 1")
                .param(articleId)
                .query(VersionRow.class)
                .optional();
    }

    /** 锁住最新版本行（SELECT … FOR UPDATE，须在事务内）并读到已提交的最新内容；发布与存草稿都先锁它，发布校验的内容就是被发布的内容。 */
    public Optional<VersionRow> lockLatestVersion(long articleId) {
        return jdbc.sql("SELECT " + VERSION_COLS
                        + " FROM b2b_kb_version WHERE article_id = ? ORDER BY version_no DESC LIMIT 1 FOR UPDATE")
                .param(articleId)
                .query(VersionRow.class)
                .optional();
    }

    public Optional<VersionRow> findVersion(long id) {
        return jdbc.sql("SELECT " + VERSION_COLS + " FROM b2b_kb_version WHERE id = ?")
                .param(id)
                .query(VersionRow.class)
                .optional();
    }
}
