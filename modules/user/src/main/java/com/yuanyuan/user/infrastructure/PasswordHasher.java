package com.yuanyuan.user.infrastructure;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

/** Argon2id（API 与鉴权规范 §8）。参数取 Spring Security 5.8 默认值（16 字节盐、32 字节哈希、并行 1、内存 16 MB、迭代 2）。 */
@Component
public class PasswordHasher {

    private final Argon2PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    /** 没有账号时也执行一次哈希比较，避免按响应时间枚举账号。 */
    private static final String DUMMY =
            Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode("dummy-password-for-timing");

    public String hash(String raw) {
        return encoder.encode(raw);
    }

    public boolean matches(String raw, String hash) {
        return encoder.matches(raw, hash == null ? DUMMY : hash);
    }
}
