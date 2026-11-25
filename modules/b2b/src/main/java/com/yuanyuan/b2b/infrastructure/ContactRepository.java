package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_company、b2b_contact、b2b_contact_token 的读写。 */
@Repository("b2bContactRepository")
public class ContactRepository {

    private static final String CONTACT =
            "SELECT c.id, c.company_id, c.email_cipher, c.name_cipher, c.phone_cipher, c.market,"
                    + " c.language, c.status, c.version, k.name AS company_name FROM b2b_contact c"
                    + " LEFT JOIN b2b_company k ON k.id = c.company_id";

    public record ContactRow(
            long id,
            long companyId,
            byte[] emailCipher,
            byte[] nameCipher,
            byte[] phoneCipher,
            String market,
            String language,
            String status,
            int version,
            String companyName) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }

        @Override
        public String toString() {
            return "ContactRow[id=" + id + ", status=" + status + "]";
        }
    }

    private final JdbcClient jdbc;

    public ContactRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- 公司 ----------

    public Optional<Long> findCompanyByDedupKey(String key) {
        return jdbc.sql("SELECT id FROM b2b_company WHERE dedup_key = ?")
                .param(key)
                .query(Long.class)
                .optional();
    }

    /** 去重键重复由唯一键抛 DuplicateKeyException。 */
    public void insertCompany(long id, String name, String market, String dedupKey, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_company (id, name, market, dedup_key, version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, 0, ?, ?)")
                .params(id, name, market, dedupKey, now, now)
                .update();
    }

    public void renameCompany(long id, String name, String dedupKey, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_company SET name = ?, dedup_key = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(name, dedupKey, now, id)
                .update();
    }

    /** 锁住公司行，返回当前的去重键（没有去重键为空串）；公司不存在为空。加锁顺序：公司（多个按 id 升序）→ 联系人 → 令牌。 */
    public Optional<String> lockCompany(long companyId) {
        return jdbc.sql("SELECT COALESCE(dedup_key, '') FROM b2b_company WHERE id = ? FOR UPDATE")
                .param(companyId)
                .query(String.class)
                .optional();
    }

    /** 公司的联系人数（当前读，调用方已 {@link #lockCompany}）。 */
    public long countContacts(long companyId) {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_contact WHERE company_id = ? FOR SHARE")
                .param(companyId)
                .query(Long.class)
                .single();
    }

    // ---------- 联系人 ----------

    public Optional<ContactRow> findByEmailHash(String emailHash) {
        return jdbc.sql(CONTACT + " WHERE c.email_hash = ?")
                .param(emailHash)
                .query(ContactRow.class)
                .optional();
    }

    public Optional<ContactRow> find(long id) {
        return jdbc.sql(CONTACT + " WHERE c.id = ?")
                .param(id)
                .query(ContactRow.class)
                .optional();
    }

    public Optional<ContactRow> lock(long id) {
        return jdbc.sql(CONTACT + " WHERE c.id = ? FOR UPDATE OF c")
                .param(id)
                .query(ContactRow.class)
                .optional();
    }

    public Optional<String> status(long id) {
        return jdbc.sql("SELECT status FROM b2b_contact WHERE id = ?")
                .param(id)
                .query(String.class)
                .optional();
    }

    /** 邮箱重复由唯一键抛 DuplicateKeyException。 */
    public void insert(
            long id,
            long companyId,
            String emailHash,
            byte[] email,
            byte[] name,
            byte[] phone,
            String market,
            String language,
            String consentVersion,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_contact (id, company_id, email_hash, email_cipher, name_cipher, phone_cipher, market,"
                        + " language, status, consent_version, consent_at, last_activity_at, version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'UNVERIFIED', ?, ?, ?, 0, ?, ?)")
                .params(
                        id,
                        companyId,
                        emailHash,
                        email,
                        name,
                        phone,
                        market,
                        language,
                        consentVersion,
                        consentVersion == null ? null : now,
                        now,
                        now,
                        now)
                .update();
    }

    /** 记一次往来并锁住联系人行；已匿名化返回 0。 */
    public int touch(long id, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_contact SET last_activity_at = GREATEST(last_activity_at, ?), updated_at = ?"
                        + " WHERE id = ? AND status <> 'ANONYMIZED'")
                .params(now, now, id)
                .update();
    }

    /** 打开过邮件链接：置 ACTIVE，记首次验证时间与往来；已匿名化返回 0。 */
    public int verify(long id, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_contact SET status = 'ACTIVE', verified_at = COALESCE(verified_at, ?),"
                        + " last_activity_at = GREATEST(last_activity_at, ?), version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status IN ('UNVERIFIED', 'ACTIVE')")
                .params(now, now, now, id)
                .update();
    }

    public int updateProfile(
            long id, long companyId, byte[] name, byte[] phone, String market, String language, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_contact SET company_id = ?, name_cipher = ?, phone_cipher = ?, market = ?,"
                        + " language = ?, last_activity_at = GREATEST(last_activity_at, ?), version = version + 1,"
                        + " updated_at = ? WHERE id = ? AND status = 'ACTIVE'")
                .params(companyId, name, phone, market, language, now, now, id)
                .update();
    }

    // ---------- 令牌 ----------

    public void insertToken(
            long id, long contactId, String purpose, String tokenHash, LocalDateTime expiresAt, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_contact_token (id, contact_id, purpose, token_hash, expires_at, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")
                .params(id, contactId, purpose, tokenHash, expiresAt, now)
                .update();
    }

    /** 最近一次签发（当前读，调用方已锁联系人行）。 */
    public Optional<LocalDateTime> lastIssued(long contactId, String purpose) {
        return jdbc.sql("SELECT created_at FROM b2b_contact_token WHERE contact_id = ? AND purpose = ?"
                        + " ORDER BY created_at DESC LIMIT 1 FOR SHARE")
                .params(contactId, purpose)
                .query(LocalDateTime.class)
                .optional();
    }

    /** 该用途在 since 之后签发的个数（当前读，调用方已锁联系人行）。 */
    public long countIssuedSince(long contactId, String purpose, LocalDateTime since) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM b2b_contact_token WHERE contact_id = ? AND purpose = ? AND created_at >= ?"
                                + " FOR SHARE")
                .params(contactId, purpose, since)
                .query(Long.class)
                .single();
    }

    /** 已签过的同一个令牌：没用掉且首次签发在 issuedAfter 之后的延长；返回它在不在（用掉的、太早的也算在）。 */
    public boolean extendToken(String tokenHash, LocalDateTime expiresAt, LocalDateTime issuedAfter) {
        jdbc.sql("UPDATE b2b_contact_token SET expires_at = ? WHERE token_hash = ? AND used_at IS NULL"
                        + " AND created_at >= ?")
                .params(expiresAt, tokenHash, issuedAfter)
                .update();
        return contactOfToken(tokenHash).isPresent();
    }

    /** 一次性消费：条件更新，影响 1 行才算数；只认能登录的用途。调用方已锁联系人行。 */
    public int consumeToken(String tokenHash, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_contact_token SET used_at = ? WHERE token_hash = ? AND used_at IS NULL"
                        + " AND expires_at > ? AND purpose IN ('LOGIN', 'INQUIRY_CONFIRM')")
                .params(now, tokenHash, now)
                .update();
    }

    public Optional<Long> contactOfToken(String tokenHash) {
        return jdbc.sql("SELECT contact_id FROM b2b_contact_token WHERE token_hash = ?")
                .param(tokenHash)
                .query(Long.class)
                .optional();
    }

    public int deleteTokensExpiredBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM b2b_contact_token WHERE expires_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }
}
