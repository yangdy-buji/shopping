package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_listing、b2b_listing_product、b2b_listing_media 的读写。 */
@Repository
public class ListingRepository {

    private static final String COLS = "id, family_id, ref_no, slug, category_id, sort, content, status,"
            + " first_published_at, unpublish_reason, version, updated_at";

    public record ListingRow(
            long id,
            long familyId,
            String refNo,
            String slug,
            long categoryId,
            int sort,
            String content,
            String status,
            LocalDateTime firstPublishedAt,
            String unpublishReason,
            int version,
            LocalDateTime updatedAt) {}

    public record ProductRel(long listingId, long productId) {}

    public record MediaRow(long listingId, int sort, String objectKey, String alt) {}

    private final JdbcClient jdbc;

    public ListingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- 展示内容 ----------

    /** 参考编号、slug、request_id 重复由唯一键抛 DuplicateKeyException。 */
    public void insert(
            long id,
            long familyId,
            String refNo,
            String slug,
            long categoryId,
            int sort,
            String content,
            String requestId,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_listing (id, family_id, ref_no, slug, category_id, sort, content, status, request_id,"
                        + " version, created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, 0, ?, ?, ?, ?)")
                .params(
                        id,
                        familyId,
                        refNo,
                        slug,
                        categoryId,
                        sort,
                        content,
                        requestId,
                        operatorId,
                        operatorId,
                        now,
                        now)
                .update();
    }

    /** 条件更新：版本不符返回 0。 */
    /** 关联产品变了而内容没变时升版本（导入追加变体产品），页面上旧版本的保存会冲突。 */
    public void touch(long id, long operatorId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_listing SET updated_by = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(operatorId, now, id)
                .update();
    }

    public int update(
            long id,
            int expectedVersion,
            long familyId,
            String refNo,
            String slug,
            long categoryId,
            int sort,
            String content,
            long operatorId,
            LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_listing SET family_id = ?, ref_no = ?, slug = ?, category_id = ?, sort = ?,"
                        + " content = ?, updated_by = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ?")
                .params(familyId, refNo, slug, categoryId, sort, content, operatorId, now, id, expectedVersion)
                .update();
    }

    /** 置已发布；首次发布时间只记第一次。条件更新，版本不符返回 0。 */
    public int publish(long id, int expectedVersion, long operatorId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_listing SET status = 'PUBLISHED', unpublish_reason = NULL,"
                        + " first_published_at = COALESCE(first_published_at, ?), updated_by = ?,"
                        + " version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND status <> 'PUBLISHED'")
                .params(now, operatorId, now, id, expectedVersion)
                .update();
    }

    /** 置已下架；只对已发布的生效，版本或状态不符返回 0。 */
    public int unpublish(long id, int expectedVersion, String reason, long operatorId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_listing SET status = 'UNPUBLISHED', unpublish_reason = ?, updated_by = ?,"
                        + " version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND status = 'PUBLISHED'")
                .params(reason, operatorId, now, id, expectedVersion)
                .update();
    }

    public Optional<ListingRow> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_listing WHERE id = ?")
                .param(id)
                .query(ListingRow.class)
                .optional();
    }

    /** 按 slug 加共享锁并读最新已提交的值（手工写跳转判“来源是不是已上架商品”，与发布串行；加锁顺序同 {@link #lock}）。 */
    public Optional<ListingRow> lockBySlug(String slug) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_listing WHERE slug = ? FOR SHARE")
                .param(slug)
                .query(ListingRow.class)
                .optional();
    }

    /** SELECT … FOR UPDATE 锁住展示内容行并读到最新已提交的值（须在事务内；加锁顺序：类目行 → 展示内容行 → 发布标记）。 */
    public Optional<ListingRow> lock(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_listing WHERE id = ? FOR UPDATE")
                .param(id)
                .query(ListingRow.class)
                .optional();
    }

    public Optional<Long> findByRequestId(String requestId) {
        return jdbc.sql("SELECT id FROM b2b_listing WHERE request_id = ?")
                .param(requestId)
                .query(Long.class)
                .optional();
    }

    /** 按参考编号精确找（导入用）。 */
    public Optional<Long> findIdByRef(String refNo) {
        return jdbc.sql("SELECT id FROM b2b_listing WHERE ref_no = ?")
                .param(refNo)
                .query(Long.class)
                .optional();
    }

    /** 按 slug 精确找（导入预检用）。 */
    public Optional<Long> findIdBySlug(String slug) {
        return jdbc.sql("SELECT id FROM b2b_listing WHERE slug = ?")
                .param(slug)
                .query(Long.class)
                .optional();
    }

    public List<ListingRow> search(Long categoryId, String status, String keyword, int limit, long offset) {
        List<Object> params = new ArrayList<>();
        String where = where(categoryId, status, keyword, params);
        params.add(limit);
        params.add(offset);
        return jdbc.sql("SELECT " + COLS + " FROM b2b_listing" + where + " ORDER BY sort, id LIMIT ? OFFSET ?")
                .params(params)
                .query(ListingRow.class)
                .list();
    }

    /** 已发布的全部展示内容（站点快照用）。 */
    public List<ListingRow> published() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_listing WHERE status = 'PUBLISHED' ORDER BY sort, ref_no")
                .query(ListingRow.class)
                .list();
    }

    /** 按 slug 取已发布的（询盘按库里的标题与编号落，不信前端文字）。 */
    public List<ListingRow> publishedBySlugs(Collection<String> slugs) {
        return slugs.isEmpty()
                ? List.of()
                : jdbc.sql("SELECT " + COLS + " FROM b2b_listing WHERE status = 'PUBLISHED' AND slug IN (:slugs)")
                        .param("slugs", slugs)
                        .query(ListingRow.class)
                        .list();
    }

    /** 曾经发布过的展示内容引用的产品（线上快照涉及哪些产品不清楚时用）。 */
    public List<Long> everPublishedProductIds() {
        return jdbc.sql("SELECT DISTINCT r.product_id FROM b2b_listing_product r"
                        + " JOIN b2b_listing l ON l.id = r.listing_id WHERE l.first_published_at IS NOT NULL")
                .query(Long.class)
                .list();
    }

    public long count(Long categoryId, String status, String keyword) {
        List<Object> params = new ArrayList<>();
        String where = where(categoryId, status, keyword, params);
        return jdbc.sql("SELECT COUNT(*) FROM b2b_listing" + where)
                .params(params)
                .query(Long.class)
                .single();
    }

    /** JSON 里的字符串按区分大小写比较，所以两边都转小写。 */
    private static String where(Long categoryId, String status, String keyword, List<Object> params) {
        StringBuilder w = new StringBuilder(" WHERE 1 = 1");
        if (categoryId != null) {
            w.append(" AND category_id = ?");
            params.add(categoryId);
        }
        if (status != null) {
            w.append(" AND status = ?");
            params.add(status);
        }
        if (keyword != null) {
            w.append(" AND (LOWER(ref_no) LIKE LOWER(?) OR slug LIKE LOWER(?)"
                    + " OR LOWER(JSON_UNQUOTE(JSON_EXTRACT(content, '$.title.en'))) LIKE LOWER(?)"
                    + " OR JSON_UNQUOTE(JSON_EXTRACT(content, '$.title.zh')) LIKE ?)");
            String like =
                    "%" + keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            for (int i = 0; i < 4; i++) {
                params.add(like);
            }
        }
        return w.toString();
    }

    // ---------- 关联产品 ----------

    public List<Long> productIds(long listingId) {
        return jdbc.sql("SELECT product_id FROM b2b_listing_product WHERE listing_id = ? ORDER BY product_id")
                .param(listingId)
                .query(Long.class)
                .list();
    }

    /** 锁后的当前读（调用方已锁展示内容行）：不受事务快照影响。 */
    public List<Long> productIdsCurrent(long listingId) {
        return jdbc.sql("SELECT product_id FROM b2b_listing_product WHERE listing_id = ? ORDER BY product_id FOR SHARE")
                .param(listingId)
                .query(Long.class)
                .list();
    }

    public List<ProductRel> productRels(Collection<Long> listingIds) {
        return listingIds.isEmpty()
                ? List.of()
                : jdbc.sql("SELECT listing_id, product_id FROM b2b_listing_product WHERE listing_id IN (:ids)"
                                + " ORDER BY listing_id, product_id")
                        .param("ids", listingIds)
                        .query(ProductRel.class)
                        .list();
    }

    /** 已发布的展示内容引用的产品（停产待办用）。 */
    public List<ProductRel> publishedProductRels() {
        return jdbc.sql("SELECT r.listing_id, r.product_id FROM b2b_listing_product r"
                        + " JOIN b2b_listing l ON l.id = r.listing_id WHERE l.status = 'PUBLISHED'")
                .query(ProductRel.class)
                .list();
    }

    /**
     * 引用该产品的展示内容。共享锁定读：别的事务刚插入还没提交的关联行也要等到它提交后看见（封禁联动不能漏），须在短事务里调用、读完即提交，不与展示内容行锁同时持有。
     */
    public List<Long> listingIdsOfProductLocking(long productId) {
        return jdbc.sql("SELECT listing_id FROM b2b_listing_product WHERE product_id = ? ORDER BY listing_id FOR SHARE")
                .param(productId)
                .query(Long.class)
                .list();
    }

    /** 调用方已锁展示内容行。只增删有变化的行；按产品 id 升序写，减少与上面锁定读互相等待的可能。 */
    public void replaceProducts(long listingId, Collection<Long> productIds, LocalDateTime now) {
        Set<Long> current = new HashSet<>(productIdsCurrent(listingId));
        Set<Long> wanted = new HashSet<>(productIds);
        for (Long id :
                current.stream().filter(x -> !wanted.contains(x)).sorted().toList()) {
            jdbc.sql("DELETE FROM b2b_listing_product WHERE listing_id = ? AND product_id = ?")
                    .params(listingId, id)
                    .update();
        }
        for (Long id :
                wanted.stream().filter(x -> !current.contains(x)).sorted().toList()) {
            jdbc.sql("INSERT INTO b2b_listing_product (listing_id, product_id, created_at) VALUES (?, ?, ?)")
                    .params(listingId, id, now)
                    .update();
        }
    }

    // ---------- 图片 ----------

    public List<MediaRow> media(Collection<Long> listingIds) {
        return listingIds.isEmpty()
                ? List.of()
                : jdbc.sql("SELECT listing_id, sort, object_key, alt FROM b2b_listing_media"
                                + " WHERE listing_id IN (:ids) ORDER BY listing_id, sort")
                        .param("ids", listingIds)
                        .query(MediaRow.class)
                        .list();
    }

    /** 锁后的当前读（调用方已锁展示内容行）。 */
    public List<MediaRow> mediaCurrent(long listingId) {
        return jdbc.sql("SELECT listing_id, sort, object_key, alt FROM b2b_listing_media"
                        + " WHERE listing_id = ? ORDER BY sort FOR SHARE")
                .param(listingId)
                .query(MediaRow.class)
                .list();
    }

    public void deleteMedia(long listingId) {
        jdbc.sql("DELETE FROM b2b_listing_media WHERE listing_id = ?")
                .param(listingId)
                .update();
    }

    public void insertMedia(long id, long listingId, int sort, String objectKey, String alt, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_listing_media (id, listing_id, sort, object_key, alt, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(id, listingId, sort, objectKey, alt, now, now)
                .update();
    }
}
