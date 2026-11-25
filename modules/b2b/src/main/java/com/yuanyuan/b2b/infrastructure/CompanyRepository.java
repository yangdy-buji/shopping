package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 后台采购商的查询与更新。公司“涉及”的商机 = 商机、其询盘、其联系人现在所属公司里有它的；只看没被合并的（被合并的询盘都已改指保留的一条），
 * 归属就是保留的一条现在的负责人，与 {@link OpportunityAdminRepository} 同口径。
 */
@Repository("b2bCompanyRepository")
public class CompanyRepository {

    private static final String VISIBLE =
            "o.merged_into IS NULL AND (:lead OR o.owner_id IS NULL OR o.owner_id = :staff)";

    private static final String CLOSED = "('WON', 'LOST', 'INVALID')";

    /** 看得到的商机与它涉及的公司。 */
    private static final String LINKS = "SELECT o.company_id, o.id AS opportunity_id FROM b2b_opportunity o WHERE "
            + VISIBLE
            + " UNION SELECT i.company_id, o.id FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id WHERE "
            + VISIBLE
            + " UNION SELECT c.company_id, o.id FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id"
            + " JOIN b2b_contact c ON c.id = i.contact_id WHERE "
            + VISIBLE
            + " UNION SELECT c.company_id, o.id FROM b2b_opportunity o JOIN b2b_contact c ON c.id = o.contact_id WHERE "
            + VISIBLE;

    /** 一家公司涉及的商机 id（不论看不看得到）。 */
    private static final String OF_COMPANY = "SELECT id FROM b2b_opportunity WHERE company_id = :company"
            + " UNION SELECT opportunity_id FROM b2b_inquiry WHERE company_id = :company"
            + " UNION SELECT i.opportunity_id FROM b2b_contact c JOIN b2b_inquiry i ON i.contact_id = c.id"
            + " WHERE c.company_id = :company"
            + " UNION SELECT p.id FROM b2b_contact c JOIN b2b_opportunity p ON p.contact_id = c.id"
            + " WHERE c.company_id = :company";

    private static final String OF_CONTACT = "SELECT opportunity_id FROM b2b_inquiry WHERE contact_id = :contact"
            + " UNION SELECT id FROM b2b_opportunity WHERE contact_id = :contact";

    /** 联系人 c 有没有涉及看得到的商机。 */
    private static final String CONTACT_VISIBLE = "(EXISTS (SELECT 1 FROM b2b_inquiry i JOIN b2b_opportunity o"
            + " ON o.id = i.opportunity_id WHERE i.contact_id = c.id AND " + VISIBLE + ")"
            + " OR EXISTS (SELECT 1 FROM b2b_opportunity o WHERE o.contact_id = c.id AND " + VISIBLE + "))";

    /** 空为不限；lead 看全部，其余看负责人为空或为 staffId 的商机涉及的。 */
    public record Filter(String keyword, String market, boolean openOnly, boolean mine, boolean lead, long staffId) {}

    public record Company(
            long id,
            String name,
            String market,
            String website,
            String scaleNote,
            String dedupKey,
            LocalDateTime anonymizedAt,
            int version,
            LocalDateTime createdAt) {

        public boolean anonymized() {
            return anonymizedAt != null;
        }

        @Override
        public String toString() {
            return "Company[" + id + "]";
        }
    }

    public record ListRow(
            long id,
            String name,
            String market,
            String website,
            String scaleNote,
            int version,
            long opportunityCount,
            LocalDateTime lastActivityAt) {

        @Override
        public String toString() {
            return "ListRow[" + id + "]";
        }
    }

    public record ContactItemRow(
            long id,
            byte[] nameCipher,
            byte[] emailCipher,
            byte[] phoneCipher,
            String market,
            String language,
            String status,
            int version,
            LocalDateTime lastActivityAt,
            String opportunityNo) {

        @Override
        public String toString() {
            return "ContactItemRow[" + id + "]";
        }
    }

    public record OwnerRow(Long ownerId, String status) {}

    public record OpportunityRow(
            long id,
            String opportunityNo,
            String status,
            String queue,
            String type,
            Long ownerId,
            String market,
            LocalDateTime lastActivityAt,
            LocalDateTime createdAt) {}

    public record InquiryRow(
            String inquiryNo,
            String opportunityNo,
            Long ownerId,
            long contactId,
            String source,
            String type,
            boolean submittedSignedIn,
            byte[] contactDiffCipher,
            LocalDateTime createdAt) {

        @Override
        public String toString() {
            return "InquiryRow[" + inquiryNo + "]";
        }
    }

    public record DiffRow(long id, String inquiryNo, long opportunityId, byte[] contactDiffCipher) {

        @Override
        public String toString() {
            return "DiffRow[" + inquiryNo + "]";
        }
    }

    private final JdbcClient jdbc;

    public CompanyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- 列表 ----------

    public List<ListRow> search(Filter f, int limit, long offset) {
        Map<String, Object> p = new HashMap<>();
        String from = from(f, p);
        p.put("limit", limit);
        p.put("offset", offset);
        return jdbc.sql("SELECT k.id, k.name, k.market, k.website, k.scale_note, k.version,"
                        + " COALESCE(a.n, 0) AS opportunity_count, COALESCE(a.last_at, k.created_at) AS last_activity_at"
                        + from + " ORDER BY last_activity_at DESC, k.id DESC LIMIT :limit OFFSET :offset")
                .params(p)
                .query(ListRow.class)
                .list();
    }

    public long count(Filter f) {
        Map<String, Object> p = new HashMap<>();
        String from = from(f, p);
        return jdbc.sql("SELECT COUNT(*)" + from).params(p).query(Long.class).single();
    }

    private static String from(Filter f, Map<String, Object> p) {
        p.put("lead", f.lead());
        p.put("staff", f.staffId());
        StringBuilder s = new StringBuilder(" FROM b2b_company k ")
                // 主管也看得到没有商机的（联系人都改挂走了的）
                .append(f.lead() && !f.openOnly() && !f.mine() ? "LEFT JOIN" : "JOIN")
                .append(" (SELECT l.company_id, COUNT(*) AS n, MAX(v.last_activity_at) AS last_at,")
                .append(" MAX(v.status NOT IN " + CLOSED
                        + ") AS has_open, MAX(COALESCE(v.owner_id = :staff, 0)) AS has_mine")
                .append(" FROM (" + LINKS + ") l JOIN b2b_opportunity v ON v.id = l.opportunity_id")
                .append(" GROUP BY l.company_id) a ON a.company_id = k.id WHERE k.anonymized_at IS NULL");
        if (f.openOnly()) {
            s.append(" AND a.has_open = 1");
        }
        if (f.mine()) {
            s.append(" AND a.has_mine = 1");
        }
        if (f.keyword() != null) {
            s.append(" AND k.name LIKE :keyword");
            p.put("keyword", "%" + escape(f.keyword()) + "%");
        }
        if (f.market() != null) {
            s.append(" AND k.market LIKE :market");
            p.put("market", escape(f.market()) + "%");
        }
        return s.toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** 各公司看得到的联系人数。 */
    public Map<Long, Long> contactCounts(Collection<Long> companyIds, boolean lead, long staffId) {
        Map<Long, Long> out = new HashMap<>();
        if (!companyIds.isEmpty()) {
            jdbc.sql("SELECT c.company_id, COUNT(*) FROM b2b_contact c WHERE c.company_id IN (:ids)"
                            + " AND c.status <> 'ANONYMIZED' AND (:lead OR " + CONTACT_VISIBLE
                            + ") GROUP BY c.company_id")
                    .param("ids", companyIds)
                    .param("lead", lead)
                    .param("staff", staffId)
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getLong(2)))
                    .list()
                    .forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    // ---------- 一家公司 ----------

    public Optional<Company> find(long id) {
        return jdbc.sql("SELECT id, name, market, website, scale_note, dedup_key, anonymized_at, version, created_at"
                        + " FROM b2b_company WHERE id = ?")
                .param(id)
                .query(Company.class)
                .optional();
    }

    public Optional<Company> lock(long id) {
        return jdbc.sql("SELECT id, name, market, website, scale_note, dedup_key, anonymized_at, version, created_at"
                        + " FROM b2b_company WHERE id = ? FOR UPDATE")
                .param(id)
                .query(Company.class)
                .optional();
    }

    /** 看得到的商机，最近往来的在前。 */
    public List<OpportunityRow> opportunities(long companyId, boolean lead, long staffId, int limit) {
        return jdbc.sql("SELECT o.id, o.opportunity_no, o.status, o.queue, o.type, o.owner_id, o.market,"
                        + " o.last_activity_at, o.created_at FROM b2b_opportunity o WHERE o.id IN (" + OF_COMPANY
                        + ") AND " + VISIBLE + " ORDER BY o.last_activity_at DESC, o.id DESC LIMIT :limit")
                .param("company", companyId)
                .param("lead", lead)
                .param("staff", staffId)
                .param("limit", limit)
                .query(OpportunityRow.class)
                .list();
    }

    /** 公司涉及的、没被合并的商机的负责人与状态。 */
    public List<OwnerRow> ownersOfCompany(long companyId) {
        return jdbc.sql("SELECT o.owner_id, o.status FROM b2b_opportunity o WHERE o.id IN (" + OF_COMPANY
                        + ") AND o.merged_into IS NULL")
                .param("company", companyId)
                .query(OwnerRow.class)
                .list();
    }

    /**
     * 锁住与公司有关的联系人（现在属于它的、有它的询盘或商机的），按 id。调用方已锁公司。锁住之后提交询盘、合并、匿名化都进不来，
     * 公司涉及哪些商机就定下来了。
     */
    public Set<Long> lockContactsOfCompany(long companyId) {
        List<Long> ids = jdbc.sql("SELECT id FROM b2b_contact WHERE company_id = :company"
                        + " UNION SELECT contact_id FROM b2b_inquiry WHERE company_id = :company"
                        + " UNION SELECT contact_id FROM b2b_opportunity WHERE company_id = :company")
                .param("company", companyId)
                .query(Long.class)
                .list();
        return ids.isEmpty()
                ? Set.of()
                : new TreeSet<>(jdbc.sql("SELECT id FROM b2b_contact WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                        .param("ids", ids)
                        .query(Long.class)
                        .list());
    }

    /** 同 {@link #ownersOfCompany}，当前读：先锁商机再复核询盘。锁到之前又多了联系人、商机的为空（调用方让用户重试）。 */
    public Optional<List<OwnerRow>> ownersOfCompanyLocking(long companyId, Set<Long> lockedContacts) {
        Set<Long> ids = new TreeSet<>(jdbc.sql(OF_COMPANY)
                .param("company", companyId)
                .query(Long.class)
                .list());
        List<OwnerRow> owners = ownersLocking(ids);
        List<Long> contacts = longs("SELECT contact_id FROM b2b_inquiry WHERE company_id = ? FOR SHARE", companyId);
        Set<Long> now = new TreeSet<>(
                longs("SELECT opportunity_id FROM b2b_inquiry WHERE company_id = ? FOR SHARE", companyId));
        now.addAll(longs(
                "SELECT i.opportunity_id FROM b2b_contact c JOIN b2b_inquiry i ON i.contact_id = c.id"
                        + " WHERE c.company_id = ? FOR SHARE",
                companyId));
        return lockedContacts.containsAll(contacts) && ids.containsAll(now) ? Optional.of(owners) : Optional.empty();
    }

    /** 联系人涉及的、没被合并的商机的负责人与状态。 */
    public List<OwnerRow> ownersOfContact(long contactId) {
        return jdbc.sql("SELECT o.owner_id, o.status FROM b2b_opportunity o WHERE o.merged_into IS NULL AND o.id IN ("
                        + OF_CONTACT + ")")
                .param("contact", contactId)
                .query(OwnerRow.class)
                .list();
    }

    /** 同 {@link #ownersOfContact}，当前读：先锁商机再复核询盘。调用方已锁联系人；锁到之前又多了商机的为空。 */
    public Optional<List<OwnerRow>> ownersOfContactLocking(long contactId) {
        Set<Long> ids = new TreeSet<>(jdbc.sql(OF_CONTACT)
                .param("contact", contactId)
                .query(Long.class)
                .list());
        List<OwnerRow> owners = ownersLocking(ids);
        List<Long> now = longs("SELECT opportunity_id FROM b2b_inquiry WHERE contact_id = ? FOR SHARE", contactId);
        return ids.containsAll(now) ? Optional.of(owners) : Optional.empty();
    }

    private List<OwnerRow> ownersLocking(Set<Long> ids) {
        // 被合并的也锁：锁住之后再看还是不是保留的一条
        return ids.isEmpty()
                ? List.of()
                : jdbc
                        .sql("SELECT owner_id, status, merged_into FROM b2b_opportunity WHERE id IN (:ids)"
                                + " ORDER BY id FOR SHARE")
                        .param("ids", ids)
                        .query((rs, n) -> rs.getObject("merged_into") != null
                                ? Optional.<OwnerRow>empty()
                                : Optional.of(new OwnerRow((Long) rs.getObject("owner_id"), rs.getString("status"))))
                        .list()
                        .stream()
                        .flatMap(Optional::stream)
                        .toList();
    }

    private List<Long> longs(String sql, long id) {
        return jdbc.sql(sql).param(id).query(Long.class).list();
    }

    /** 现在的联系人里看得到的（主管含已匿名化的），先来的在前。 */
    public List<ContactItemRow> contacts(long companyId, boolean lead, long staffId) {
        return jdbc.sql("SELECT c.id, c.name_cipher, c.email_cipher, c.phone_cipher, c.market, c.language, c.status,"
                        + " c.version, c.last_activity_at,"
                        + " (SELECT o.opportunity_no FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id"
                        + " WHERE i.contact_id = c.id AND " + VISIBLE
                        + " ORDER BY i.created_at DESC, i.id DESC LIMIT 1)"
                        + " AS opportunity_no"
                        + " FROM b2b_contact c WHERE c.company_id = :company AND (:lead OR " + CONTACT_VISIBLE
                        + ") ORDER BY c.id")
                .param("company", companyId)
                .param("lead", lead)
                .param("staff", staffId)
                .query(ContactItemRow.class)
                .list();
    }

    /** 看得到的商机里，本公司或本公司现在的联系人的询盘，新的在前。 */
    public List<InquiryRow> inquiries(long companyId, boolean lead, long staffId, int limit) {
        return jdbc.sql(
                        "SELECT i.inquiry_no, o.opportunity_no, o.owner_id, i.contact_id, i.source, i.type, i.submitted_signed_in,"
                                + " i.contact_diff_cipher, i.created_at FROM b2b_inquiry i"
                                + " JOIN b2b_opportunity o ON o.id = i.opportunity_id WHERE i.id IN ("
                                + "SELECT id FROM b2b_inquiry WHERE company_id = :company UNION SELECT q.id FROM b2b_contact c"
                                + " JOIN b2b_inquiry q ON q.contact_id = c.id WHERE c.company_id = :company) AND "
                                + VISIBLE
                                + " ORDER BY i.created_at DESC, i.id DESC LIMIT :limit")
                .param("company", companyId)
                .param("lead", lead)
                .param("staff", staffId)
                .param("limit", limit)
                .query(InquiryRow.class)
                .list();
    }

    // ---------- 联系人 ----------

    /** 联系人的询盘所在的商机（被合并的询盘已改指保留的一条）。调用方已锁联系人，与合并串行。 */
    public Set<Long> opportunitiesOfContact(long contactId) {
        return new TreeSet<>(jdbc.sql("SELECT opportunity_id FROM b2b_inquiry WHERE contact_id = ? FOR SHARE")
                .param(contactId)
                .query(Long.class)
                .list());
    }

    // ---------- 差异（调用方已锁联系人） ----------

    public List<DiffRow> diffs(long contactId) {
        return jdbc.sql("SELECT id, inquiry_no, opportunity_id, contact_diff_cipher FROM b2b_inquiry"
                        + " WHERE contact_id = ? AND contact_diff_cipher IS NOT NULL ORDER BY id")
                .param(contactId)
                .query(DiffRow.class)
                .list();
    }

    public List<DiffRow> diffsLocking(long contactId) {
        return jdbc.sql("SELECT id, inquiry_no, opportunity_id, contact_diff_cipher FROM b2b_inquiry"
                        + " WHERE contact_id = ? AND contact_diff_cipher IS NOT NULL ORDER BY id FOR UPDATE")
                .param(contactId)
                .query(DiffRow.class)
                .list();
    }

    /** 负责人（这条询盘所在、没被合并的商机的），未分派为 0；没有这条商机为空。locking：当前读，调用方已按顺序锁过它。 */
    public Optional<Long> ownerOf(long opportunityId, boolean locking) {
        return jdbc.sql("SELECT COALESCE(owner_id, 0) FROM b2b_opportunity WHERE id = ? AND merged_into IS NULL"
                        + (locking ? " FOR SHARE" : ""))
                .param(opportunityId)
                .query(Long.class)
                .optional();
    }

    public void setDiff(long inquiryId, byte[] diff, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_inquiry SET contact_diff_cipher = ?, updated_at = ? WHERE id = ?")
                .params(diff, now, inquiryId)
                .update();
    }

    // ---------- 更新 ----------

    public int update(
            long id,
            int version,
            String name,
            String market,
            String website,
            String scaleNote,
            String dedupKey,
            LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_company SET name = ?, market = ?, website = ?, scale_note = ?, dedup_key = ?,"
                        + " version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND anonymized_at IS NULL")
                .params(name, market, website, scaleNote, dedupKey, now, id, version)
                .update();
    }

    public void setDedupKey(long id, String dedupKey, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_company SET dedup_key = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(dedupKey, now, id)
                .update();
    }
}
