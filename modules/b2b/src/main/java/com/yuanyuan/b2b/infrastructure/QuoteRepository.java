package com.yuanyuan.b2b.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * b2b_quote、b2b_quote_line 的读写。报价归建它的那条商机，合并后不改（报价号与版本已经发出去）；“整组”= 保留的一条与并进它的
 * （merged_into 直接指向保留的一条，见 {@link OpportunityAdminRepository#repointMerged}）。
 */
@Repository("b2bQuoteRepository")
public class QuoteRepository {

    private static final String SELECT =
            "SELECT q.id, q.quote_no, q.opportunity_id, o.opportunity_no, COALESCE(o.merged_into, o.id) AS root_id,"
                    + " q.contact_id, q.buyer_company, q.version_no, q.status, q.currency, q.total, q.trade_terms,"
                    + " q.valid_until, q.lead_time, q.payment_terms, q.remark, q.language, q.sent_at, q.version, q.updated_at"
                    + " FROM b2b_quote q JOIN b2b_opportunity o ON o.id = q.opportunity_id";

    public record Row(
            long id,
            String quoteNo,
            long opportunityId,
            String opportunityNo,
            long rootId,
            long contactId,
            String buyerCompany,
            int versionNo,
            String status,
            String currency,
            BigDecimal total,
            String tradeTerms,
            LocalDate validUntil,
            String leadTime,
            String paymentTerms,
            String remark,
            String language,
            LocalDateTime sentAt,
            int version,
            LocalDateTime updatedAt) {

        public boolean sent() {
            return "SENT".equals(status);
        }

        @Override
        public String toString() {
            return "Row[" + quoteNo + "]";
        }
    }

    public record LineRow(
            long quoteId,
            int sort,
            Long listingId,
            String refNo,
            String title,
            long quantity,
            String unit,
            BigDecimal unitPrice,
            BigDecimal lineTotal) {}

    /** 可改的内容。 */
    public record Content(
            String buyerCompany,
            String currency,
            BigDecimal total,
            String tradeTerms,
            LocalDate validUntil,
            String leadTime,
            String paymentTerms,
            String remark,
            String language) {

        @Override
        public String toString() {
            return "Content[total=" + total + "]";
        }
    }

    /** 整组里已有的版本与状态（锁定读）。 */
    public record VersionRow(long id, long opportunityId, int versionNo, String status) {}

    private final JdbcClient jdbc;

    public QuoteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Row> ofGroup(long rootId) {
        return jdbc.sql(SELECT + " WHERE o.id = ? OR o.merged_into = ?"
                        + " ORDER BY q.version_no DESC, q.created_at DESC, q.id DESC")
                .params(rootId, rootId)
                .query(Row.class)
                .list();
    }

    public Optional<Row> find(String quoteNo) {
        return jdbc.sql(SELECT + " WHERE q.quote_no = ?")
                .param(quoteNo)
                .query(Row.class)
                .optional();
    }

    public Optional<Row> lock(String quoteNo) {
        return jdbc.sql(SELECT + " WHERE q.quote_no = ? FOR UPDATE OF q")
                .param(quoteNo)
                .query(Row.class)
                .optional();
    }

    /** 整组的版本（当前读，调用方已锁商机行）。 */
    public List<VersionRow> versionsLocking(long rootId) {
        return jdbc.sql("SELECT q.id, q.opportunity_id, q.version_no, q.status FROM b2b_quote q"
                        + " JOIN b2b_opportunity o ON o.id = q.opportunity_id WHERE o.id = ? OR o.merged_into = ?"
                        + " FOR UPDATE OF q")
                .params(rootId, rootId)
                .query(VersionRow.class)
                .list();
    }

    public void insert(
            long id,
            String quoteNo,
            long opportunityId,
            long contactId,
            int versionNo,
            Content c,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_quote (id, quote_no, opportunity_id, contact_id, buyer_company, version_no, status,"
                        + " currency, total, trade_terms, valid_until, lead_time, payment_terms, remark, language, version,"
                        + " created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?)")
                .params(
                        id,
                        quoteNo,
                        opportunityId,
                        contactId,
                        c.buyerCompany(),
                        versionNo,
                        c.currency(),
                        c.total(),
                        c.tradeTerms(),
                        c.validUntil(),
                        c.leadTime(),
                        c.paymentTerms(),
                        c.remark(),
                        c.language(),
                        operatorId,
                        operatorId,
                        now,
                        now)
                .update();
    }

    /** 只改草稿。 */
    public int update(long id, int version, long contactId, Content c, long operatorId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_quote SET contact_id = ?, buyer_company = ?, currency = ?, total = ?, trade_terms = ?, valid_until = ?,"
                                + " lead_time = ?, payment_terms = ?, remark = ?, language = ?, updated_by = ?, version = version + 1,"
                                + " updated_at = ? WHERE id = ? AND version = ? AND status = 'DRAFT'")
                .params(
                        contactId,
                        c.buyerCompany(),
                        c.currency(),
                        c.total(),
                        c.tradeTerms(),
                        c.validUntil(),
                        c.leadTime(),
                        c.paymentTerms(),
                        c.remark(),
                        c.language(),
                        operatorId,
                        now,
                        id,
                        version)
                .update();
    }

    /** 只删草稿。 */
    public int deleteDraft(long id, int version) {
        int n = jdbc.sql("DELETE FROM b2b_quote WHERE id = ? AND version = ? AND status = 'DRAFT'")
                .params(id, version)
                .update();
        if (n > 0) {
            jdbc.sql("DELETE FROM b2b_quote_line WHERE quote_id = ?").param(id).update();
        }
        return n;
    }

    /** 发送即锁定。 */
    public int markSent(
            long id, int version, String buyerCompany, String language, long operatorId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_quote SET status = 'SENT', buyer_company = ?, language = ?, sent_by = ?, sent_at = ?,"
                                + " updated_by = ?, version = version + 1, updated_at = ?"
                                + " WHERE id = ? AND version = ? AND status = 'DRAFT'")
                .params(buyerCompany, language, operatorId, now, operatorId, now, id, version)
                .update();
    }

    /** 合并商机时把草稿改到保留的一条（草稿的版本号没发出去，可以重排）。 */
    public int moveDraft(long id, long opportunityId, int versionNo, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_quote SET opportunity_id = ?, version_no = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'DRAFT'")
                .params(opportunityId, versionNo, now, id)
                .update();
    }

    public void replaceLines(long quoteId, List<LineRow> lines, List<Long> ids, LocalDateTime now) {
        jdbc.sql("DELETE FROM b2b_quote_line WHERE quote_id = ?").param(quoteId).update();
        for (int i = 0; i < lines.size(); i++) {
            LineRow l = lines.get(i);
            jdbc.sql(
                            "INSERT INTO b2b_quote_line (id, quote_id, sort, listing_id, ref_no, title, quantity, unit, unit_price,"
                                    + " line_total, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(
                            ids.get(i),
                            quoteId,
                            i,
                            l.listingId(),
                            l.refNo(),
                            l.title(),
                            l.quantity(),
                            l.unit(),
                            l.unitPrice(),
                            l.lineTotal(),
                            now)
                    .update();
        }
    }

    public List<LineRow> lines(Collection<Long> quoteIds) {
        return quoteIds.isEmpty()
                ? List.of()
                : jdbc.sql("SELECT quote_id, sort, listing_id, ref_no, title, quantity, unit, unit_price, line_total"
                                + " FROM b2b_quote_line WHERE quote_id IN (:ids) ORDER BY quote_id, sort")
                        .param("ids", quoteIds)
                        .query(LineRow.class)
                        .list();
    }

    // ---------- 买家 ----------

    /** 这条询盘所属商机（整组）里发给本人的、已发送的。 */
    public List<Row> sentForInquiry(long contactId, String inquiryNo) {
        return jdbc.sql(SELECT + " JOIN b2b_inquiry i ON i.opportunity_id = COALESCE(o.merged_into, o.id)"
                        + " JOIN b2b_contact c ON c.id = q.contact_id AND c.status <> 'ANONYMIZED'"
                        + " WHERE i.inquiry_no = ? AND i.contact_id = ? AND q.contact_id = ? AND q.status = 'SENT'"
                        + " ORDER BY q.sent_at DESC, q.id DESC")
                .params(inquiryNo, contactId, contactId)
                .query(Row.class)
                .list();
    }

    public Optional<Row> sentTo(long contactId, String quoteNo) {
        return jdbc.sql(SELECT + " JOIN b2b_contact c ON c.id = q.contact_id AND c.status <> 'ANONYMIZED'"
                        + " WHERE q.quote_no = ? AND q.contact_id = ? AND q.status = 'SENT'")
                .params(quoteNo, contactId)
                .query(Row.class)
                .optional();
    }
}
