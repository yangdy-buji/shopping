package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 匿名化联系人：跨 b2b 各表的清除语句。 */
@Repository("b2bContactPrivacyRepository")
public class ContactPrivacyRepository {

    public record MarketRow(long id, String market) {}

    public record FileRow(long id, String objectKey) {}

    private final JdbcClient jdbc;

    public ContactPrivacyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 联系人涉及的公司：本人的，以及历次询盘、商机上记的。 */
    public List<Long> companyIds(long contactId) {
        return jdbc.sql("SELECT company_id FROM b2b_contact WHERE id = :c"
                        + " UNION SELECT company_id FROM b2b_inquiry WHERE contact_id = :c"
                        + " UNION SELECT company_id FROM b2b_opportunity WHERE contact_id = :c ORDER BY 1")
                .param("c", contactId)
                .query(Long.class)
                .list();
    }

    /** 同 {@link #companyIds}，当前读（调用方已锁联系人）。 */
    public List<Long> companyIdsLocking(long contactId) {
        List<Long> out = new ArrayList<>();
        out.addAll(longs("SELECT company_id FROM b2b_contact WHERE id = ? FOR SHARE", contactId));
        out.addAll(longs("SELECT company_id FROM b2b_inquiry WHERE contact_id = ? FOR SHARE", contactId));
        out.addAll(longs("SELECT company_id FROM b2b_opportunity WHERE contact_id = ? FOR SHARE", contactId));
        return out.stream().distinct().sorted().toList();
    }

    public void lockCompany(long id) {
        jdbc.sql("SELECT id FROM b2b_company WHERE id = ? FOR UPDATE")
                .param(id)
                .query(Long.class)
                .optional();
    }

    /** 联系人涉及的商机：本人是主联系人的、有本人询盘的，及并进它们的。按 id 锁住。 */
    public List<Long> lockOpportunities(long contactId) {
        List<Long> roots = jdbc.sql("SELECT id FROM b2b_opportunity WHERE contact_id = :c"
                        + " UNION SELECT opportunity_id FROM b2b_inquiry WHERE contact_id = :c")
                .param("c", contactId)
                .query(Long.class)
                .list();
        if (roots.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(
                        "SELECT id FROM b2b_opportunity WHERE id IN (:ids) OR merged_into IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids", roots)
                .query(Long.class)
                .list();
    }

    public int clearContact(long id, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_contact SET email_hash = NULL, email_cipher = NULL, name_cipher = NULL,"
                                + " phone_cipher = NULL, market = NULL, status = 'ANONYMIZED',"
                                + " anonymized_at = COALESCE(anonymized_at, ?), version = version + 1, updated_at = ? WHERE id = ?")
                .params(now, now, id)
                .update();
    }

    public void deleteTokens(long contactId) {
        jdbc.sql("DELETE FROM b2b_contact_token WHERE contact_id = ?")
                .param(contactId)
                .update();
    }

    public int clearInquiries(long contactId, LocalDateTime now) {
        int n = jdbc.sql("UPDATE b2b_inquiry SET quantity_note_cipher = NULL, message_cipher = NULL,"
                        + " product_note_cipher = NULL, contact_diff_cipher = NULL, request_fingerprint = NULL,"
                        + " source_page = NULL, utm = NULL, anonymized_at = COALESCE(anonymized_at, ?), updated_at = ?"
                        + " WHERE contact_id = ?")
                .params(now, now, contactId)
                .update();
        jdbc.sql("UPDATE b2b_inquiry_item t JOIN b2b_inquiry i ON i.id = t.inquiry_id SET t.quantity_note = NULL"
                        + " WHERE i.contact_id = ?")
                .param(contactId)
                .update();
        return n;
    }

    /** 附件此后读不到；对象稍后删（{@link #filesToPurge}）。 */
    public int claimAttachments(long contactId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_attachment a JOIN b2b_inquiry i ON i.id = a.inquiry_id SET a.file_name_cipher = NULL,"
                                + " a.purge_at = COALESCE(a.purge_at, ?) WHERE i.contact_id = ? AND a.deleted_at IS NULL")
                .params(now, contactId)
                .update();
    }

    /** 时间线文字与关闭原因：分不清文字里写的是谁，整条商机一起清。 */
    public void clearOpportunities(Collection<Long> ids, LocalDateTime now) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE b2b_opportunity_event SET note_cipher = NULL WHERE opportunity_id IN (:ids)"
                        + " AND note_cipher IS NOT NULL")
                .param("ids", ids)
                .update();
        jdbc.sql("UPDATE b2b_opportunity SET close_reason = NULL, updated_at = :now WHERE id IN (:ids)")
                .param("now", now)
                .param("ids", ids)
                .update();
    }

    public void clearQuotes(long contactId, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_quote SET remark = NULL, buyer_company = NULL, updated_at = ? WHERE contact_id = ?")
                .params(now, contactId)
                .update();
    }

    /** 没有其他未匿名的联系人在用这家公司（本人的公司或询盘上记的）。调用方已锁公司行。 */
    public boolean companyUnused(long companyId) {
        long contacts = jdbc.sql(
                        "SELECT COUNT(*) FROM b2b_contact WHERE company_id = ? AND status <> 'ANONYMIZED' FOR SHARE")
                .param(companyId)
                .query(Long.class)
                .single();
        long inquiries = jdbc.sql("SELECT COUNT(*) FROM b2b_inquiry i JOIN b2b_contact c ON c.id = i.contact_id"
                        + " WHERE i.company_id = ? AND c.status <> 'ANONYMIZED' FOR SHARE")
                .param(companyId)
                .query(Long.class)
                .single();
        return contacts == 0 && inquiries == 0;
    }

    public int clearCompany(long id, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_company SET name = '', website = NULL, scale_note = NULL, dedup_key = NULL,"
                        + " market = NULL, anonymized_at = COALESCE(anonymized_at, ?), version = version + 1, updated_at = ?"
                        + " WHERE id = ?")
                .params(now, now, id)
                .update();
    }

    public List<MarketRow> inquiryMarkets(long contactId) {
        return jdbc.sql("SELECT id, market FROM b2b_inquiry WHERE contact_id = ?")
                .param(contactId)
                .query(MarketRow.class)
                .list();
    }

    public List<MarketRow> opportunityMarkets(long contactId) {
        return jdbc.sql("SELECT id, market FROM b2b_opportunity WHERE contact_id = ?")
                .param(contactId)
                .query(MarketRow.class)
                .list();
    }

    public void setInquiryMarket(long id, String market) {
        jdbc.sql("UPDATE b2b_inquiry SET market = ? WHERE id = ?")
                .params(market, id)
                .update();
    }

    public void setOpportunityMarket(long id, String market) {
        jdbc.sql("UPDATE b2b_opportunity SET market = ? WHERE id = ?")
                .params(market, id)
                .update();
    }

    // ---------- 对象删除 ----------

    /** 某个联系人待删的附件对象；contactId 为 null 取全部。 */
    public List<FileRow> filesToPurge(Long contactId, int limit) {
        return jdbc.sql("SELECT a.id, a.object_key FROM b2b_attachment a JOIN b2b_inquiry i ON i.id = a.inquiry_id"
                        + " WHERE a.purge_at IS NOT NULL AND a.deleted_at IS NULL AND (:c IS NULL OR i.contact_id = :c)"
                        + " ORDER BY a.purge_at, a.id LIMIT :limit")
                .param("c", contactId)
                .param("limit", limit)
                .query(FileRow.class)
                .list();
    }

    public void markFileDeleted(long id, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_attachment SET deleted_at = ? WHERE id = ? AND deleted_at IS NULL")
                .params(now, id)
                .update();
    }

    // ---------- 留存 ----------

    /** 最后往来（本人的与所涉商机的）都早于 before、还没匿名化的。 */
    public List<Long> expired(LocalDateTime before, long afterId, int limit) {
        return jdbc.sql(
                        "SELECT c.id FROM b2b_contact c WHERE c.status IN ('UNVERIFIED', 'ACTIVE') AND c.last_activity_at < :before"
                                + " AND c.id > :after"
                                + " AND NOT EXISTS (SELECT 1 FROM b2b_opportunity o WHERE o.contact_id = c.id AND o.last_activity_at >= :before)"
                                + " AND NOT EXISTS (SELECT 1 FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id"
                                + " WHERE i.contact_id = c.id AND o.last_activity_at >= :before)"
                                + " ORDER BY c.id LIMIT :limit")
                .param("before", before)
                .param("after", afterId)
                .param("limit", limit)
                .query(Long.class)
                .list();
    }

    /** since 之后有没有往来（当前读，调用方已锁联系人）。 */
    public boolean activeSince(long contactId, LocalDateTime since) {
        boolean contact = !longsSince(
                        "SELECT id FROM b2b_contact WHERE id = ? AND last_activity_at >= ? FOR SHARE", contactId, since)
                .isEmpty();
        return contact
                || !longsSince(
                                "SELECT id FROM b2b_opportunity WHERE contact_id = ? AND last_activity_at >= ? FOR SHARE",
                                contactId,
                                since)
                        .isEmpty()
                || !longsSince(
                                "SELECT o.id FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id"
                                        + " WHERE i.contact_id = ? AND o.last_activity_at >= ? FOR SHARE",
                                contactId,
                                since)
                        .isEmpty();
    }

    private List<Long> longsSince(String sql, long id, LocalDateTime since) {
        return jdbc.sql(sql).params(id, since).query(Long.class).list();
    }

    private List<Long> longs(String sql, long id) {
        return jdbc.sql(sql).param(id).query(Long.class).list();
    }
}
