package com.yuanyuan.b2b.infrastructure;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_redirect：站点旧路径跳转。 */
@Repository
public class RedirectRepository {

    public record RedirectRow(String fromPath, String toPath) {}

    private final JdbcClient jdbc;

    public RedirectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<RedirectRow> list() {
        return jdbc.sql("SELECT from_path, to_path FROM b2b_redirect ORDER BY from_path")
                .query(RedirectRow.class)
                .list();
    }
}
