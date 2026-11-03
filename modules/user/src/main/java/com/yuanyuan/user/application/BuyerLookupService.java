package com.yuanyuan.user.application;

import com.yuanyuan.user.api.BuyerLookupApi;
import com.yuanyuan.user.domain.BuyerStatus;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 按邮箱哈希识别买家（user.email_hash 生成列 + 索引，V202612222302；变更 iteration-4 #310）。 */
@Service
class BuyerLookupService implements BuyerLookupApi {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    private final JdbcClient jdbc;

    BuyerLookupService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Long> buyerIdByEmailHash(String emailHash) {
        if (emailHash == null) {
            return Optional.empty();
        }
        String h = emailHash.trim().toLowerCase(java.util.Locale.ROOT);
        if (!SHA256_HEX.matcher(h).matches()) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT id FROM `user` WHERE email_hash = :h AND status IN (:active) LIMIT 1")
                .param("h", h)
                .param("active", java.util.List.of(BuyerStatus.NORMAL.name(), BuyerStatus.FROZEN.name()))
                .query(Long.class)
                .optional();
    }
}
