package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.id.IdGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * migrate 角色（部署前的一次性任务）的上下文必须能启动：领域模块新增的 Bean 依赖不能只在 web / worker 下可用。
 * 迭代 1 切片 2 合并后 dev 部署曾因 migrate 角色缺 IdGenerator 失败，本测试守住这一点。
 * MigrateRunner 会 System.exit，这里用 mock 替换。
 */
@SpringBootTest(properties = "management.server.port=0")
@ActiveProfiles({"migrate", "test"})
class MigrateProfileTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }
    }

    @MockitoBean
    MigrateRunner runner;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    IdGenerator ids;

    @Test
    void migrateContextStartsAppliesFlywayAndRefusesToIssueIds() {
        Integer applied = jdbc.sql("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1")
                .query(Integer.class)
                .single();
        assertThat(applied).isPositive();
        assertThatThrownBy(ids::nextId).isInstanceOf(IllegalStateException.class);
    }
}
