package com.yuanyuan.user.infrastructure;

import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 买家密码哈希（user.password_hash，cn-#97）。不放进 {@link UserRow}：那里有整行回写（updateById），带上哈希会把并发改掉的密码写回去，
 * 也会让哈希随账号对象到处传。写入都是条件更新。
 */
@Component
public class BuyerPasswordStore {

    private final JdbcClient jdbc;

    public BuyerPasswordStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 没有账号或没设过密码时为空。 */
    public Optional<String> hashOf(long userId) {
        return jdbc.sql("SELECT password_hash FROM `user` WHERE id = :id AND password_hash IS NOT NULL")
                .param("id", userId)
                .query(String.class)
                .optional();
    }

    /** 以读到的旧哈希（可空）与账号状态为条件写入；期间密码已改、账号被封禁或注销时返回 false。 */
    public boolean replace(long userId, String expectedHash, String status, String newHash, LocalDateTime now) {
        return jdbc.sql("""
            UPDATE `user` SET password_hash = :next, version = version + 1, updated_at = :now
            WHERE id = :id AND status = :status AND password_hash <=> :expected\
            """)
                        .param("next", newHash)
                        .param("now", now)
                        .param("id", userId)
                        .param("status", status)
                        .param("expected", expectedHash)
                        .update()
                > 0;
    }

    /** 密码登录成功：比对期间密码被改、账号被封禁或注销时返回 false，不登录。 */
    public boolean touchLogin(long userId, String expectedHash, String status, LocalDateTime now) {
        return jdbc.sql("""
            UPDATE `user` SET last_login_at = :now, updated_at = :now
            WHERE id = :id AND status = :status AND password_hash = :expected\
            """)
                        .param("now", now)
                        .param("id", userId)
                        .param("status", status)
                        .param("expected", expectedHash)
                        .update()
                > 0;
    }
}
