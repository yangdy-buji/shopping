package com.yuanyuan.b2b.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_inquiry、b2b_inquiry_item 的读写，与采购商看自己的报价（b2b_quote 只读）。 */
@Repository("b2bInquiryRepository")
public class InquiryRepository {

    public record ReceiptRow(String inquiryNo, String opportunityNo, String requestFingerprint) {}

    public record NewInquiry(
            long id,
            String inquiryNo,
            String requestId,
            String fingerprint,
            long contactId,
            long companyId,
            long opportunityId,
            String source,
            String type,
            String market,
            byte[] quantityNote,
            byte[] message,
            byte[] productNote,
            byte[] contactDiff,
            String language,
            String sourcePage,
            String utm,
            Long chatSessionId,
            boolean submittedSignedIn,
            String consentVersion) {}

    public record ItemRow(
            long inquiryId, int sort, long listingId, long categoryId, String slug, String refNo, String title) {}

    /** 采购商自己的询盘与所属商机的状态。 */
    public record MineRow(
            long id,
            String inquiryNo,
            String type,
            String market,
            byte[] quantityNoteCipher,
            byte[] messageCipher,
            byte[] productNoteCipher,
            String language,
            Long chatSessionId,
            boolean submittedSignedIn,
            long contactId,
            long opportunityId,
            String opportunityStatus,
            LocalDateTime createdAt) {}

    public record QuoteRow(
            long opportunityId,
            String quoteNo,
            int versionNo,
            String currency,
            BigDecimal total,
            LocalDateTime sentAt,
            LocalDate validUntil) {}

    private static final String MINE =
            "SELECT i.id, i.inquiry_no, i.type, i.market, i.quantity_note_cipher, i.message_cipher,"
                    + " i.product_note_cipher, i.language, i.chat_session_id, i.submitted_signed_in, i.contact_id, i.opportunity_id,"
                    + " o.status AS opportunity_status, i.created_at"
                    + " FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id";

    private final JdbcClient jdbc;

    public InquiryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ReceiptRow> findByRequestId(String requestId) {
        return jdbc.sql("SELECT i.inquiry_no, o.opportunity_no, i.request_fingerprint FROM b2b_inquiry i"
                        + " JOIN b2b_opportunity o ON o.id = i.opportunity_id WHERE i.request_id = ?")
                .param(requestId)
                .query(ReceiptRow.class)
                .optional();
    }

    /** 幂等键重复由唯一键抛 DuplicateKeyException。 */
    public void insert(NewInquiry q, LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO b2b_inquiry (id, inquiry_no, request_id, request_fingerprint, contact_id, company_id,"
                                + " opportunity_id, source, type, market, quantity_note_cipher, message_cipher, product_note_cipher,"
                                + " contact_diff_cipher, language, source_page, utm, chat_session_id, submitted_signed_in, consent_version, consent_at,"
                                + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        q.id(),
                        q.inquiryNo(),
                        q.requestId(),
                        q.fingerprint(),
                        q.contactId(),
                        q.companyId(),
                        q.opportunityId(),
                        q.source(),
                        q.type(),
                        q.market(),
                        q.quantityNote(),
                        q.message(),
                        q.productNote(),
                        q.contactDiff(),
                        q.language(),
                        q.sourcePage(),
                        q.utm(),
                        q.chatSessionId(),
                        q.submittedSignedIn() ? 1 : 0,
                        q.consentVersion(),
                        q.consentVersion() == null ? null : now,
                        now,
                        now)
                .update();
    }

    public void insertItem(long id, ItemRow item, LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO b2b_inquiry_item (id, inquiry_id, sort, listing_id, category_id, slug, ref_no, title, created_at)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        id,
                        item.inquiryId(),
                        item.sort(),
                        item.listingId(),
                        item.categoryId(),
                        item.slug(),
                        item.refNo(),
                        item.title(),
                        now)
                .update();
    }

    public List<ItemRow> items(Collection<Long> inquiryIds) {
        return inquiryIds.isEmpty()
                ? List.of()
                : jdbc.sql("SELECT inquiry_id, sort, listing_id, category_id, slug, ref_no, title FROM b2b_inquiry_item"
                                + " WHERE inquiry_id IN (:ids) ORDER BY inquiry_id, sort")
                        .param("ids", inquiryIds)
                        .query(ItemRow.class)
                        .list();
    }

    public List<ItemRow> itemsOfOpportunity(long opportunityId) {
        return jdbc.sql("SELECT t.inquiry_id, t.sort, t.listing_id, t.category_id, t.slug, t.ref_no, t.title"
                        + " FROM b2b_inquiry_item t JOIN b2b_inquiry i ON i.id = t.inquiry_id"
                        + " WHERE i.opportunity_id = ? ORDER BY t.inquiry_id, t.sort")
                .param(opportunityId)
                .query(ItemRow.class)
                .list();
    }

    public Optional<MineRow> findByNo(String inquiryNo) {
        return jdbc.sql(MINE + " WHERE i.inquiry_no = ?")
                .param(inquiryNo)
                .query(MineRow.class)
                .optional();
    }

    public List<MineRow> mine(long contactId, int limit, long offset) {
        return jdbc.sql(MINE + " WHERE i.contact_id = ? ORDER BY i.created_at DESC, i.id DESC LIMIT ? OFFSET ?")
                .params(contactId, limit, offset)
                .query(MineRow.class)
                .list();
    }

    public long countMine(long contactId) {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_inquiry WHERE contact_id = ?")
                .param(contactId)
                .query(Long.class)
                .single();
    }

    /**
     * 发给该联系人的报价（只有 SENT）：报价归商机，同一商机可能有别的联系人的询盘，所以按联系人过滤。商机合并后报价留在原商机，
     * 这里按保留的一条归组（opportunity_id 返回保留的一条）。
     */
    public List<QuoteRow> sentQuotes(long contactId, Collection<Long> opportunityIds) {
        return opportunityIds.isEmpty()
                ? List.of()
                : jdbc.sql(
                                "SELECT COALESCE(o.merged_into, o.id) AS opportunity_id, q.quote_no, q.version_no, q.currency, q.total,"
                                        + " q.sent_at, q.valid_until FROM b2b_quote q JOIN b2b_opportunity o ON o.id = q.opportunity_id"
                                        + " WHERE q.contact_id = :contact AND COALESCE(o.merged_into, o.id) IN (:ids)"
                                        + " AND q.status = 'SENT' ORDER BY 1, q.version_no DESC, q.sent_at DESC")
                        .param("contact", contactId)
                        .param("ids", opportunityIds)
                        .query(QuoteRow.class)
                        .list();
    }
}
