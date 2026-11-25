package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 后台商机的查询与更新（b2b_opportunity、b2b_opportunity_event，联查询盘、公司、联系人）。 */
@Repository("b2bOpportunityAdminRepository")
public class OpportunityAdminRepository {

    private static final String CLOSED = "('WON', 'LOST', 'INVALID')";

    /** 归属一律按保留的一条算：被合并的看 merged_into 那条现在的负责人。 */
    private static final String OWNER = "IF(o.merged_into IS NULL, o.owner_id, m.owner_id)";

    private static final String ROOT = " LEFT JOIN b2b_opportunity m ON m.id = o.merged_into";

    private static final String COLS =
            "o.id, o.opportunity_no, o.contact_id, o.company_id, o.status, o.queue, o.type, " + OWNER
                    + " AS owner_id, o.source,"
                    + " o.market, o.category_id, o.next_follow_at, o.first_followed_at, o.chat_session_id, o.merged_into,"
                    + " o.close_reason, o.closed_at, o.last_activity_at, o.version, o.created_at";

    private static final String VIEW = "SELECT " + COLS
            + ", k.name AS company_name, c.name_cipher, c.email_cipher, c.phone_cipher, m.opportunity_no AS merged_no"
            + " FROM b2b_opportunity o LEFT JOIN b2b_company k ON k.id = o.company_id"
            + " LEFT JOIN b2b_contact c ON c.id = o.contact_id" + ROOT;

    /** @param ownerId 负责人；被合并的是保留的一条的负责人 */
    public record Row(
            long id,
            String opportunityNo,
            long contactId,
            long companyId,
            String status,
            String queue,
            String type,
            Long ownerId,
            String source,
            String market,
            Long categoryId,
            LocalDateTime nextFollowAt,
            LocalDateTime firstFollowedAt,
            Long chatSessionId,
            Long mergedInto,
            String closeReason,
            LocalDateTime closedAt,
            LocalDateTime lastActivityAt,
            int version,
            LocalDateTime createdAt) {

        @Override
        public String toString() {
            return "Row[" + opportunityNo + "]";
        }
    }

    public record ViewRow(
            long id,
            String opportunityNo,
            long contactId,
            long companyId,
            String status,
            String queue,
            String type,
            Long ownerId,
            String source,
            String market,
            Long categoryId,
            LocalDateTime nextFollowAt,
            LocalDateTime firstFollowedAt,
            Long chatSessionId,
            Long mergedInto,
            String closeReason,
            LocalDateTime closedAt,
            LocalDateTime lastActivityAt,
            int version,
            LocalDateTime createdAt,
            String companyName,
            byte[] nameCipher,
            byte[] emailCipher,
            byte[] phoneCipher,
            String mergedNo) {

        @Override
        public String toString() {
            return "ViewRow[" + opportunityNo + "]";
        }
    }

    /** 筛选条件（空为不限）；可见范围 = lead，或负责人（被合并的按保留的一条）为空或为 staffId。 */
    public record Filter(
            Collection<String> statuses,
            String queue,
            Long ownerId,
            boolean unassigned,
            Long categoryId,
            String market,
            String source,
            String type,
            boolean followDue,
            String keyword,
            boolean includeMerged,
            boolean lead,
            long staffId,
            LocalDateTime now) {}

    public record InquiryRow(
            long id,
            String inquiryNo,
            long contactId,
            String source,
            String type,
            Boolean submittedSignedIn,
            String market,
            byte[] quantityNoteCipher,
            byte[] messageCipher,
            byte[] productNoteCipher,
            byte[] contactDiffCipher,
            String language,
            String sourcePage,
            String utm,
            Long chatSessionId,
            LocalDateTime createdAt) {

        @Override
        public String toString() {
            return "InquiryRow[" + inquiryNo + "]";
        }
    }

    public record EventRow(
            long id,
            String type,
            String actorType,
            Long actorId,
            Long refId,
            String fromStatus,
            String toStatus,
            String meta,
            byte[] noteCipher,
            String originNo,
            LocalDateTime createdAt) {

        @Override
        public String toString() {
            return "EventRow[" + id + "]";
        }
    }

    public record DuplicateRow(
            String opportunityNo, String companyName, String status, long contactId, LocalDateTime createdAt) {}

    public record ItemTitle(long opportunityId, String title) {}

    public record DueRow(
            long id, String opportunityNo, Long ownerId, LocalDateTime nextFollowAt, LocalDateTime createdAt) {}

    private final JdbcClient jdbc;

    public OpportunityAdminRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- 查询 ----------

    public List<ViewRow> search(Filter f, int limit, long offset) {
        Map<String, Object> p = new HashMap<>();
        String where = where(f, p);
        p.put("limit", limit);
        p.put("offset", offset);
        String order = f.followDue() ? " ORDER BY o.next_follow_at, o.id" : " ORDER BY o.created_at DESC, o.id DESC";
        return jdbc.sql(VIEW + where + order + " LIMIT :limit OFFSET :offset")
                .params(p)
                .query(ViewRow.class)
                .list();
    }

    /** 导出用：按建立时间倒序的游标分页（期间有新增、改动也不重不漏）。游标为空取第一批。 */
    public List<ViewRow> scan(Filter f, LocalDateTime beforeCreatedAt, long beforeId, int limit) {
        Map<String, Object> p = new HashMap<>();
        String where = where(f, p);
        if (beforeCreatedAt != null) {
            where += " AND (o.created_at < :cursorAt OR (o.created_at = :cursorAt AND o.id < :cursorId))";
            p.put("cursorAt", beforeCreatedAt);
            p.put("cursorId", beforeId);
        }
        p.put("limit", limit);
        return jdbc.sql(VIEW + where + " ORDER BY o.created_at DESC, o.id DESC LIMIT :limit")
                .params(p)
                .query(ViewRow.class)
                .list();
    }

    public long count(Filter f) {
        Map<String, Object> p = new HashMap<>();
        String where = where(f, p);
        return jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity o LEFT JOIN b2b_company k ON k.id = o.company_id" + ROOT
                        + where)
                .params(p)
                .query(Long.class)
                .single();
    }

    private static String where(Filter f, Map<String, Object> p) {
        StringBuilder w = new StringBuilder(" WHERE 1 = 1");
        if (!f.lead()) {
            w.append(" AND (" + OWNER + " IS NULL OR " + OWNER + " = :staff)");
            p.put("staff", f.staffId());
        }
        if (!f.includeMerged()) {
            w.append(" AND o.merged_into IS NULL");
        }
        if (!f.statuses().isEmpty()) {
            w.append(" AND o.status IN (:statuses)");
            p.put("statuses", f.statuses());
        }
        if (f.queue() != null) {
            w.append(" AND o.queue = :queue");
            p.put("queue", f.queue());
        }
        if (f.unassigned()) {
            w.append(" AND " + OWNER + " IS NULL");
        } else if (f.ownerId() != null) {
            w.append(" AND " + OWNER + " = :owner");
            p.put("owner", f.ownerId());
        }
        if (f.categoryId() != null) {
            w.append(" AND (o.category_id = :category OR EXISTS (SELECT 1 FROM b2b_inquiry_item t JOIN b2b_inquiry ti"
                    + " ON ti.id = t.inquiry_id WHERE t.category_id = :category AND ti.opportunity_id = o.id))");
            p.put("category", f.categoryId());
        }
        if (f.market() != null) {
            w.append(" AND o.market LIKE :market");
            p.put("market", like(f.market()));
        }
        if (f.source() != null) {
            w.append(" AND o.source = :source");
            p.put("source", f.source());
        }
        if (f.type() != null) {
            w.append(" AND o.type = :type");
            p.put("type", f.type());
        }
        if (f.followDue()) {
            w.append(" AND o.next_follow_at <= :now AND o.status NOT IN " + CLOSED);
            p.put("now", f.now());
        }
        if (f.keyword() != null) {
            w.append(" AND (o.opportunity_no = :kw OR k.name LIKE :kwLike"
                    + " OR EXISTS (SELECT 1 FROM b2b_inquiry q WHERE q.inquiry_no = :kw AND q.opportunity_id = o.id))");
            p.put("kw", f.keyword());
            p.put("kwLike", like(f.keyword()));
        }
        return w.toString();
    }

    /** 前缀匹配，转义通配符。 */
    private static String like(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    public Optional<ViewRow> view(String opportunityNo) {
        return jdbc.sql(VIEW + " WHERE o.opportunity_no = ?")
                .param(opportunityNo)
                .query(ViewRow.class)
                .optional();
    }

    public Optional<Row> find(String opportunityNo) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_opportunity o" + ROOT + " WHERE o.opportunity_no = ?")
                .param(opportunityNo)
                .query(Row.class)
                .optional();
    }

    public Optional<Row> lock(String opportunityNo) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_opportunity o" + ROOT
                        + " WHERE o.opportunity_no = ? FOR UPDATE OF o")
                .param(opportunityNo)
                .query(Row.class)
                .optional();
    }

    public List<ItemTitle> itemTitles(Collection<Long> opportunityIds) {
        return opportunityIds.isEmpty()
                ? List.of()
                : jdbc.sql(
                                "SELECT i.opportunity_id, t.title FROM b2b_inquiry_item t JOIN b2b_inquiry i"
                                        + " ON i.id = t.inquiry_id WHERE i.opportunity_id IN (:ids) ORDER BY t.inquiry_id, t.sort")
                        .param("ids", opportunityIds)
                        .query(ItemTitle.class)
                        .list();
    }

    public List<InquiryRow> inquiries(long opportunityId) {
        return jdbc.sql("SELECT id, inquiry_no, contact_id, source, type, submitted_signed_in, market,"
                        + " quantity_note_cipher, message_cipher, product_note_cipher, contact_diff_cipher, language,"
                        + " source_page, utm, chat_session_id, created_at FROM b2b_inquiry WHERE opportunity_id = ?"
                        + " ORDER BY created_at, id")
                .param(opportunityId)
                .query(InquiryRow.class)
                .list();
    }

    public Map<Long, Integer> inquiryCounts(Collection<Long> opportunityIds) {
        Map<Long, Integer> out = new HashMap<>();
        if (!opportunityIds.isEmpty()) {
            jdbc.sql(
                            "SELECT opportunity_id, COUNT(*) FROM b2b_inquiry WHERE opportunity_id IN (:ids) GROUP BY opportunity_id")
                    .param("ids", opportunityIds)
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getInt(2)))
                    .list()
                    .forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    public List<EventRow> events(long opportunityId) {
        return jdbc.sql("SELECT e.id, e.type, e.actor_type, e.actor_id, e.ref_id, e.from_status, e.to_status, e.meta,"
                        + " e.note_cipher, x.opportunity_no AS origin_no, e.created_at FROM b2b_opportunity_event e"
                        + " LEFT JOIN b2b_opportunity x ON x.id = e.origin_opportunity_id WHERE e.opportunity_id = ?"
                        + " ORDER BY e.created_at DESC, e.id DESC")
                .param(opportunityId)
                .query(EventRow.class)
                .list();
    }

    /** 并进来的商机号。 */
    public List<String> mergedFrom(long opportunityId) {
        return jdbc.sql("SELECT opportunity_no FROM b2b_opportunity WHERE merged_into = ? ORDER BY id")
                .param(opportunityId)
                .query(String.class)
                .list();
    }

    /** 同联系人或同公司、没被合并过的其他商机，新的在前。 */
    public List<DuplicateRow> duplicates(long id, long contactId, long companyId, int limit) {
        return jdbc.sql("SELECT o.opportunity_no, k.name AS company_name, o.status, o.contact_id, o.created_at"
                        + " FROM b2b_opportunity o LEFT JOIN b2b_company k ON k.id = o.company_id"
                        + " WHERE o.id <> ? AND o.merged_into IS NULL AND (o.contact_id = ? OR o.company_id = ?)"
                        + " ORDER BY o.created_at DESC LIMIT ?")
                .params(id, contactId, companyId, limit)
                .query(DuplicateRow.class)
                .list();
    }

    /** 商机各询盘的联系人（锁定读，写路径用，调用方已锁商机行）。 */
    public List<Long> contactIdsLocking(long opportunityId) {
        return jdbc.sql("SELECT contact_id FROM b2b_inquiry WHERE opportunity_id = ? FOR SHARE")
                .param(opportunityId)
                .query(Long.class)
                .list();
    }

    /** 几条商机涉及的联系人（主联系人与各询盘的），升序。普通读：合并前先据此锁联系人，锁住商机后再按当前读复核。 */
    public List<Long> contactIds(Collection<String> opportunityNos) {
        return jdbc.sql("SELECT contact_id FROM b2b_opportunity WHERE opportunity_no IN (:nos)"
                        + " UNION SELECT i.contact_id FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id"
                        + " WHERE o.opportunity_no IN (:nos) ORDER BY 1")
                .param("nos", opportunityNos)
                .query(Long.class)
                .list();
    }

    // ---------- 计数 ----------

    public long countNew(String queue, boolean lead, long staffId) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM b2b_opportunity WHERE status = 'NEW' AND queue = ? AND merged_into IS NULL"
                                + " AND (? OR owner_id IS NULL OR owner_id = ?)")
                .params(queue, lead, staffId)
                .query(Long.class)
                .single();
    }

    public long countFollowDue(LocalDateTime now, boolean lead, long staffId) {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity WHERE next_follow_at <= ? AND status NOT IN " + CLOSED
                        + " AND merged_into IS NULL AND (? OR owner_id IS NULL OR owner_id = ?)")
                .params(now, lead, staffId)
                .query(Long.class)
                .single();
    }

    // ---------- 更新（都按 version 条件更新，影响 0 行即冲突） ----------

    public int updateStatus(
            long id,
            int version,
            String status,
            String closeReason,
            LocalDateTime closedAt,
            LocalDateTime nextFollowAt,
            LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_opportunity SET status = ?, close_reason = ?, closed_at = ?, next_follow_at = ?,"
                        + " first_followed_at = COALESCE(first_followed_at, ?), last_activity_at = GREATEST(last_activity_at, ?),"
                        + " version = version + 1, updated_at = ? WHERE id = ? AND version = ? AND merged_into IS NULL")
                .params(status, closeReason, closedAt, nextFollowAt, now, now, now, id, version)
                .update();
    }

    public int updateOwner(long id, int version, long ownerId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_opportunity SET owner_id = ?, last_activity_at = GREATEST(last_activity_at, ?),"
                        + " version = version + 1, updated_at = ? WHERE id = ? AND version = ? AND merged_into IS NULL")
                .params(ownerId, now, now, id, version)
                .update();
    }

    public int updateFollowAt(long id, int version, LocalDateTime nextFollowAt, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_opportunity SET next_follow_at = ?, first_followed_at = COALESCE(first_followed_at, ?),"
                                + " last_activity_at = GREATEST(last_activity_at, ?), version = version + 1, updated_at = ?"
                                + " WHERE id = ? AND version = ? AND merged_into IS NULL")
                .params(nextFollowAt, now, now, now, id, version)
                .update();
    }

    /** 记一次员工跟进（备注、建报价），不升版本。 */
    public void followed(long id, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_opportunity SET first_followed_at = COALESCE(first_followed_at, ?),"
                        + " last_activity_at = GREATEST(last_activity_at, ?), updated_at = ? WHERE id = ?")
                .params(now, now, now, id)
                .update();
    }

    // ---------- 合并 ----------

    public int markMerged(long id, int version, long into, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_opportunity SET status = 'INVALID', merged_into = ?, close_reason = NULL,"
                        + " closed_at = COALESCE(closed_at, ?), next_follow_at = NULL, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND merged_into IS NULL")
                .params(into, now, now, id, version)
                .update();
    }

    /** 之前并进 from 的改指 to：merged_into 永远直接指向保留的一条。 */
    public void repointMerged(long from, long to, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_opportunity SET merged_into = ?, updated_at = ? WHERE merged_into = ?")
                .params(to, now, from)
                .update();
    }

    public void moveInquiries(long from, long to, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_inquiry SET opportunity_id = ?, updated_at = ? WHERE opportunity_id = ?")
                .params(to, now, from)
                .update();
    }

    public void moveEvents(long from, long to) {
        jdbc.sql(
                        "UPDATE b2b_opportunity_event SET origin_opportunity_id = COALESCE(origin_opportunity_id, opportunity_id),"
                                + " opportunity_id = ? WHERE opportunity_id = ?")
                .params(to, from)
                .update();
    }

    /** 保留的一条补上缺的：负责人、类目；跟进时间取早的；往来取晚的；队列、类型与状态由调用方算好。 */
    public int absorb(long id, int version, Row source, String queue, String type, String status, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_opportunity SET queue = ?, type = ?, status = ?, owner_id = COALESCE(owner_id, ?),"
                        + " category_id = COALESCE(category_id, ?),"
                        + " next_follow_at = LEAST(COALESCE(next_follow_at, ?), COALESCE(?, next_follow_at)),"
                        + " first_followed_at = COALESCE(first_followed_at, ?),"
                        + " last_activity_at = GREATEST(last_activity_at, ?), version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND merged_into IS NULL")
                .params(
                        queue,
                        type,
                        status,
                        source.ownerId(),
                        source.categoryId(),
                        source.nextFollowAt(),
                        source.nextFollowAt(),
                        source.firstFollowedAt(),
                        now,
                        now,
                        id,
                        version)
                .update();
    }

    // ---------- 提醒 ----------

    /** 下次跟进已到期、这次到期还没提醒过的（按 id 分批）。 */
    public List<DueRow> followDue(LocalDateTime now, long afterId, int limit) {
        return jdbc.sql("SELECT id, opportunity_no, owner_id, next_follow_at, created_at FROM b2b_opportunity"
                        + " WHERE next_follow_at <= ? AND status NOT IN " + CLOSED + " AND merged_into IS NULL"
                        + " AND (follow_reminded_for IS NULL OR follow_reminded_for <> next_follow_at) AND id > ?"
                        + " ORDER BY id LIMIT ?")
                .params(now, afterId, limit)
                .query(DueRow.class)
                .list();
    }

    /** 只有跟进时间没改过才算提醒过。 */
    public int markFollowReminded(long id, LocalDateTime nextFollowAt) {
        return jdbc.sql("UPDATE b2b_opportunity SET follow_reminded_for = ? WHERE id = ? AND next_follow_at = ?")
                .params(nextFollowAt, id, nextFollowAt)
                .update();
    }

    /** 建了一段时间还没有首次跟进、没提醒过的。 */
    public List<DueRow> firstFollowOverdue(LocalDateTime createdBefore, long afterId, int limit) {
        return jdbc.sql("SELECT id, opportunity_no, owner_id, next_follow_at, created_at FROM b2b_opportunity"
                        + " WHERE status = 'NEW' AND first_followed_at IS NULL AND created_at <= ? AND merged_into IS NULL"
                        + " AND first_follow_reminded_at IS NULL AND id > ? ORDER BY id LIMIT ?")
                .params(createdBefore, afterId, limit)
                .query(DueRow.class)
                .list();
    }

    public int markFirstFollowReminded(long id, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_opportunity SET first_follow_reminded_at = ? WHERE id = ? AND first_follow_reminded_at IS NULL")
                .params(now, id)
                .update();
    }
}
