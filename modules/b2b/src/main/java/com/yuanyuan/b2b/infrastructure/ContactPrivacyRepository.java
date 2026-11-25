package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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

    /**
     * 锁住联系人涉及的商机并返回它们：本人是主联系人的、有本人询盘的，及并进它们的。调用方已锁联系人。
     * 直接取排他锁：先共享再升级会与正在改同一条的人互相等。
     */
    public Set<Long> lockOpportunities(long contactId) {
        Set<Long> out = new TreeSet<>(
                longs("SELECT id FROM b2b_opportunity WHERE contact_id = ? ORDER BY id FOR UPDATE", contactId));
        List<Long> ofInquiries =
                longs("SELECT opportunity_id FROM b2b_inquiry WHERE contact_id = ? FOR SHARE", contactId);
        if (!ofInquiries.isEmpty()) {
            out.addAll(jdbc.sql("SELECT id FROM b2b_opportunity WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                    .param("ids", new TreeSet<>(ofInquiries))
                    .query(Long.class)
                    .list());
        }
        if (!out.isEmpty()) {
            out.addAll(jdbc.sql("SELECT id FROM b2b_opportunity WHERE merged_into IN (:ids) ORDER BY id FOR UPDATE")
                    .param("ids", new TreeSet<>(out))
                    .query(Long.class)
                    .list());
        }
        return out;
    }

    /** 本人的询盘与本人为主联系人的商机关联的聊天会话（当前读；调用方已锁联系人与商机）。 */
    public List<Long> chatSessionIds(long contactId) {
        Set<Long> out = new TreeSet<>(longs(
                "SELECT chat_session_id FROM b2b_inquiry WHERE contact_id = ? AND chat_session_id IS NOT NULL FOR SHARE",
                contactId));
        out.addAll(longs(
                "SELECT chat_session_id FROM b2b_opportunity WHERE contact_id = ? AND chat_session_id IS NOT NULL FOR SHARE",
                contactId));
        return List.copyOf(out);
    }

    /** 同 {@link #chatSessionIds}，去掉还有其他未匿名联系人的询盘或商机的会话。 */
    public List<Long> chatSessionIdsWithoutOthers(long contactId) {
        return chatSessionIds(contactId).stream()
                .filter(id ->
                        jdbc.sql("SELECT (SELECT COUNT(*) FROM b2b_inquiry i JOIN b2b_contact c ON c.id = i.contact_id"
                                                + " WHERE i.chat_session_id = :s AND i.contact_id <> :c"
                                                + " AND c.status <> 'ANONYMIZED')"
                                                + " + (SELECT COUNT(*) FROM b2b_opportunity o JOIN b2b_contact c"
                                                + " ON c.id = o.contact_id WHERE o.chat_session_id = :s"
                                                + " AND o.contact_id <> :c AND c.status <> 'ANONYMIZED')")
                                        .param("s", id)
                                        .param("c", contactId)
                                        .query(Long.class)
                                        .single()
                                == 0)
                .toList();
    }

    public int clearContact(long id, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_contact SET email_hash = NULL, email_cipher = NULL, name_cipher = NULL,"
                                + " phone_cipher = NULL, market = NULL, status = 'ANONYMIZED',"
                                + " anonymized_at = COALESCE(anonymized_at, ?), version = version + 1, updated_at = ? WHERE id = ?")
                .params(now, now, id)
                .update();
    }

    /**
     * 更正邮箱的短留存记录：本人的，以及旧地址是本人现在或以前邮箱的（同一地址先后登记在别的联系人名下）。
     * 须在清联系人之前调：要用本人现在的邮箱索引。
     */
    public void deleteEmailChanges(long contactId) {
        List<String> hashes = jdbc.sql("SELECT email_hash FROM b2b_contact WHERE id = :c AND email_hash IS NOT NULL"
                        + " UNION SELECT old_email_hash FROM b2b_contact_email_change WHERE contact_id = :c")
                .param("c", contactId)
                .query(String.class)
                .list();
        jdbc.sql("DELETE FROM b2b_contact_email_change WHERE contact_id = ?")
                .param(contactId)
                .update();
        if (!hashes.isEmpty()) {
            jdbc.sql("DELETE FROM b2b_contact_email_change WHERE old_email_hash IN (:hashes)")
                    .param("hashes", hashes)
                    .update();
        }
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

    /** 草稿删掉；已发送的留编号、版本、金额与数量，自由文字（条款、备注、抬头、明细的名称与编号、单位）清掉。 */
    public void clearQuotes(long contactId, LocalDateTime now) {
        jdbc.sql("DELETE l FROM b2b_quote_line l JOIN b2b_quote q ON q.id = l.quote_id"
                        + " WHERE q.contact_id = ? AND q.status = 'DRAFT'")
                .param(contactId)
                .update();
        jdbc.sql("DELETE FROM b2b_quote WHERE contact_id = ? AND status = 'DRAFT'")
                .param(contactId)
                .update();
        jdbc.sql("UPDATE b2b_quote SET remark = NULL, buyer_company = NULL, trade_terms = NULL, lead_time = NULL,"
                        + " payment_terms = NULL, updated_at = ? WHERE contact_id = ?")
                .params(now, contactId)
                .update();
        jdbc.sql("UPDATE b2b_quote_line l JOIN b2b_quote q ON q.id = l.quote_id SET l.title = '', l.ref_no = NULL,"
                        + " l.unit = NULL WHERE q.contact_id = ?")
                .param(contactId)
                .update();
    }

    /** 没有其他未匿名的联系人在用这家公司（本人的公司或询盘上记的）。调用方已锁公司行。 */
    public boolean companyUnused(long companyId) {
        long contacts = companyContacts(companyId);
        long inquiries = jdbc.sql("SELECT COUNT(*) FROM b2b_inquiry i JOIN b2b_contact c ON c.id = i.contact_id"
                        + " WHERE i.company_id = ? AND c.status <> 'ANONYMIZED' FOR SHARE")
                .param(companyId)
                .query(Long.class)
                .single();
        return contacts == 0 && inquiries == 0;
    }

    /** 公司现在的、未匿名化的联系人数（当前读）。 */
    public long companyContacts(long companyId) {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_contact WHERE company_id = ? AND status <> 'ANONYMIZED' FOR SHARE")
                .param(companyId)
                .query(Long.class)
                .single();
    }

    public int clearCompany(long id, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_company SET name = '', website = NULL, scale_note = NULL, dedup_key = NULL,"
                        + " market = NULL, anonymized_at = COALESCE(anonymized_at, ?), version = version + 1, updated_at = ?"
                        + " WHERE id = ?")
                .params(now, now, id)
                .update();
    }

    /** 规模备注是员工写的自由文字，分不清写的是谁：公司还有别人在用也清。 */
    public void clearScaleNote(long id, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_company SET scale_note = NULL, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND scale_note IS NOT NULL")
                .params(now, id)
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

    /** 某个联系人待删的附件对象，按 id 分批；contactId 为 null 取全部。 */
    public List<FileRow> filesToPurge(Long contactId, long afterId, int limit) {
        return jdbc.sql("SELECT a.id, a.object_key FROM b2b_attachment a JOIN b2b_inquiry i ON i.id = a.inquiry_id"
                        + " WHERE a.purge_at IS NOT NULL AND a.deleted_at IS NULL AND (:c IS NULL OR i.contact_id = :c)"
                        + " AND a.id > :after ORDER BY a.id LIMIT :limit")
                .param("c", contactId)
                .param("after", afterId)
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
