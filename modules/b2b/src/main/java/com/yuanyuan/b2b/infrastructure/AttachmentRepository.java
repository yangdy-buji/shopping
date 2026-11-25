package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_attachment 的读写。 */
@Repository("b2bAttachmentRepository")
public class AttachmentRepository {

    public record AttachmentRow(
            long id,
            Long inquiryId,
            String objectKey,
            byte[] fileNameCipher,
            String contentType,
            long sizeBytes,
            LocalDateTime deletedAt) {}

    /** 后台读取：附件与所属询盘、商机。 */
    public record BoundRow(
            long id,
            String objectKey,
            byte[] fileNameCipher,
            String contentType,
            long sizeBytes,
            String inquiryNo,
            String opportunityNo) {}

    public record PurgeRow(long id, String objectKey) {}

    private static final String COLS =
            "id, inquiry_id, object_key, file_name_cipher, content_type, size_bytes, deleted_at";

    private final JdbcClient jdbc;

    public AttachmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(
            long id,
            String tokenHash,
            String objectKey,
            byte[] fileName,
            String contentType,
            long size,
            String ipHash,
            LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO b2b_attachment (id, upload_token_hash, object_key, file_name_cipher, content_type, size_bytes,"
                                + " ip_hash, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, tokenHash, objectKey, fileName, contentType, size, ipHash, now)
                .update();
    }

    /** 同一来源在 since 之后上传、还没被引用的个数。 */
    public long countUnbound(String ipHash, LocalDateTime since) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM b2b_attachment WHERE ip_hash = ? AND created_at >= ? AND inquiry_id IS NULL")
                .params(ipHash, since)
                .query(Long.class)
                .single();
    }

    /** 引用到询盘：没被引用、没被清理认领、没过期才成功，否则 0。 */
    public int bind(String tokenHash, long inquiryId, LocalDateTime uploadedAfter, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_attachment SET inquiry_id = ?, bound_at = ?, ip_hash = NULL"
                                + " WHERE upload_token_hash = ? AND inquiry_id IS NULL AND purge_at IS NULL AND created_at >= ?")
                .params(inquiryId, now, tokenHash, uploadedAfter)
                .update();
    }

    public List<AttachmentRow> ofInquiry(long inquiryId) {
        return jdbc.sql(
                        "SELECT " + COLS
                                + " FROM b2b_attachment WHERE inquiry_id = ? AND deleted_at IS NULL AND purge_at IS NULL ORDER BY id")
                .param(inquiryId)
                .query(AttachmentRow.class)
                .list();
    }

    public Optional<BoundRow> findBound(long id) {
        return jdbc.sql(
                        "SELECT a.id, a.object_key, a.file_name_cipher, a.content_type, a.size_bytes, i.inquiry_no,"
                                + " o.opportunity_no FROM b2b_attachment a JOIN b2b_inquiry i ON i.id = a.inquiry_id"
                                + " JOIN b2b_opportunity o ON o.id = i.opportunity_id WHERE a.id = ? AND a.deleted_at IS NULL AND a.purge_at IS NULL")
                .param(id)
                .query(BoundRow.class)
                .optional();
    }

    /** 没处理过的在前；删对象失败过的按次数退避（1、2、4 … 24 小时）再试，不挡后面的。 */
    public List<PurgeRow> purgeable(LocalDateTime uploadedBefore, LocalDateTime now, int limit) {
        return jdbc.sql("SELECT id, object_key FROM b2b_attachment WHERE inquiry_id IS NULL AND created_at < ?"
                        + " AND (purge_at IS NULL OR purge_at <= ? - INTERVAL LEAST(24, POW(2, LEAST(purge_attempts, 10) - 1)) HOUR)"
                        + " ORDER BY purge_at IS NOT NULL, purge_at, created_at, id LIMIT ?")
                .params(uploadedBefore, now, limit)
                .query(PurgeRow.class)
                .list();
    }

    /** 认领：之后不能再被引用。删对象失败的下一轮可以再认领。 */
    public int claimPurge(long id, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_attachment SET purge_at = ?, purge_attempts = purge_attempts + 1 WHERE id = ? AND inquiry_id IS NULL")
                .params(now, id)
                .update();
    }

    public void deletePurged(long id) {
        jdbc.sql("DELETE FROM b2b_attachment WHERE id = ? AND inquiry_id IS NULL AND purge_at IS NOT NULL")
                .param(id)
                .update();
    }
}
