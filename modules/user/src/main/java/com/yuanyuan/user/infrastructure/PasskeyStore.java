package com.yuanyuan.user.infrastructure;

import com.yuanyuan.common.id.IdGenerator;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 通行密钥表 user_passkey（cn-#152）。 */
@Component
public class PasskeyStore {

    /** 一行通行密钥；{@code id} 为 0 表示还没写入。 */
    public record Row(
            long id,
            long userId,
            byte[] userHandle,
            byte[] credentialId,
            byte[] credentialData,
            long signCount,
            boolean backupEligible,
            boolean backedUp,
            String transports,
            String label,
            LocalDateTime createdAt,
            LocalDateTime lastUsedAt) {}

    private static final String COLUMNS = """
            SELECT id, user_id, user_handle, credential_id, credential_data, sign_count, backup_eligible, backed_up,
                   transports, label, created_at, last_used_at
            FROM user_passkey\
            """;

    private final JdbcClient jdbc;
    private final IdGenerator ids;

    public PasskeyStore(JdbcClient jdbc, IdGenerator ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    public List<Row> ofUser(long userId) {
        return jdbc.sql(COLUMNS + " WHERE user_id = :u ORDER BY created_at, id")
                .param("u", userId)
                .query(Row.class)
                .list();
    }

    public Optional<Row> byCredential(byte[] credentialId) {
        return jdbc.sql(COLUMNS + " WHERE credential_id = :c")
                .param("c", credentialId)
                .query(Row.class)
                .optional();
    }

    /**
     * 锁住账号行后按上限写入，同一账号并发开通不会超出上限。返回新 id；账号状态已变或到上限时为空。
     * 凭证已存在时抛 {@link org.springframework.dao.DuplicateKeyException}。
     */
    @Transactional
    public Optional<Long> insertWithinLimit(Row r, String userStatus, int limit) {
        boolean live = jdbc.sql("SELECT id FROM `user` WHERE id = :u AND status = :s FOR UPDATE")
                .param("u", r.userId())
                .param("s", userStatus)
                .query(Long.class)
                .optional()
                .isPresent();
        int count = jdbc.sql("SELECT COUNT(*) FROM user_passkey WHERE user_id = :u")
                .param("u", r.userId())
                .query(Integer.class)
                .single();
        if (!live || count >= limit) {
            return Optional.empty();
        }
        long id = ids.nextId();
        jdbc.sql("""
                INSERT INTO user_passkey (id, user_id, user_handle, credential_id, credential_data, sign_count,
                                          backup_eligible, backed_up, transports, label, created_at)
                VALUES (:id, :u, :handle, :credential, :data, :count, :eligible, :backed, :transports, :label, :now)\
                """)
                .param("id", id)
                .param("u", r.userId())
                .param("handle", r.userHandle())
                .param("credential", r.credentialId())
                .param("data", r.credentialData())
                .param("count", r.signCount())
                .param("eligible", r.backupEligible())
                .param("backed", r.backedUp())
                .param("transports", r.transports())
                .param("label", r.label())
                .param("now", r.createdAt())
                .update();
        return Optional.of(id);
    }

    /** 登录成功：以读到的签名计数与账号状态为条件更新；期间被删除、被别处用过或账号被封禁时返回 false，不登录。 */
    @Transactional
    public boolean touchLogin(Row r, long signCount, boolean backedUp, String userStatus, LocalDateTime now) {
        int user = jdbc.sql("""
                UPDATE `user` SET last_login_at = :now, updated_at = :now WHERE id = :u AND status = :s\
                """)
                .param("now", now)
                .param("u", r.userId())
                .param("s", userStatus)
                .update();
        return user > 0
                && jdbc.sql("""
                        UPDATE user_passkey SET sign_count = :next, backed_up = :backed, last_used_at = :now
                        WHERE id = :id AND sign_count = :read\
                        """)
                                .param("next", signCount)
                                .param("backed", backedUp)
                                .param("now", now)
                                .param("id", r.id())
                                .param("read", r.signCount())
                                .update()
                        > 0;
    }

    public boolean delete(long userId, long id) {
        return jdbc.sql("DELETE FROM user_passkey WHERE id = :id AND user_id = :u")
                        .param("id", id)
                        .param("u", userId)
                        .update()
                > 0;
    }
}
