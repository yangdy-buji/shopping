package com.yuanyuan.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedMySql;
import com.yuanyuan.user.domain.PresetRoles;
import com.yuanyuan.user.domain.PresetRoles.PresetRole;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 预设角色常量与迁移脚本的最终状态一致（变更 5-#785）：在空库上跑完全部 Flyway 迁移后读 admin_role 的预置行比对。
 * 以后改了授权迁移却没改 {@link PresetRoles}（Passport 目录登记的预设角色来源），本测试失败。
 *
 * <p>放在 app 而不是 user 模块：迁移脚本（仓库根 db/migration 打进 app 的 classpath）与 Testcontainers 只在 app 的测试依赖里。
 */
class PresetRolesTest {

    static final MySQLContainer MYSQL = SharedMySql.emptyDatabase();
    static Map<Long, Row> rows;

    record Row(String name, Set<String> permissions) {}

    @BeforeAll
    static void migrate() throws Exception {
        MYSQL.start();
        Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        JsonMapper json = JsonMapper.builder().build();
        rows = new LinkedHashMap<>();
        try (Connection c = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
                Statement s = c.createStatement();
                ResultSet rs =
                        s.executeQuery("SELECT id, name, permissions FROM admin_role WHERE preset = 1 ORDER BY id")) {
            while (rs.next()) {
                String[] codes = json.readValue(rs.getString("permissions"), String[].class);
                rows.put(rs.getLong("id"), new Row(rs.getString("name"), new TreeSet<>(Set.of(codes))));
            }
        }
    }

    @AfterAll
    static void stop() {
        MYSQL.stop();
    }

    @Test
    void presetRoleIdsMatchTheGlobalTable() {
        assertThat(PresetRoles.ALL.stream().collect(Collectors.toMap(PresetRole::localId, PresetRole::key)))
                .containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                        Map.entry(1L, "admin"),
                        Map.entry(2L, "self_ops"),
                        Map.entry(3L, "warehouse"),
                        Map.entry(4L, "cs"),
                        Map.entry(5L, "finance"),
                        Map.entry(6L, "compliance"),
                        Map.entry(7L, "cs_lead"),
                        Map.entry(8L, "ops"),
                        Map.entry(29L, "legal"),
                        Map.entry(30L, "technician"),
                        Map.entry(31L, "risk"),
                        Map.entry(32L, "b2b_sales"),
                        Map.entry(33L, "b2b_lead")));
    }

    @Test
    void presetRolesEqualDatabaseStateAfterAllMigrations() {
        assertThat(rows.keySet()).containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 29L, 30L, 31L, 32L, 33L);
        assertThat(PresetRoles.ALL).extracting(PresetRole::localId).containsExactlyInAnyOrderElementsOf(rows.keySet());
        for (PresetRole role : PresetRoles.ALL) {
            Row row = rows.get(role.localId());
            assertThat(row).as("admin_role id %d", role.localId()).isNotNull();
            assertThat(role.name()).as("name of id %d", role.localId()).isEqualTo(row.name());
            assertThat(new TreeSet<>(role.permissions()))
                    .as("permissions of id %d (%s)", role.localId(), role.key())
                    .isEqualTo(row.permissions());
        }
        assertThat(rows.get(1L).permissions()).containsExactly("*");
    }
}
