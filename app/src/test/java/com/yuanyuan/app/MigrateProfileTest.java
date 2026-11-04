package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.id.IdGenerator;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * migrate 角色（部署前的一次性任务）的上下文必须能启动：领域模块新增的 Bean 依赖不能只在 web / worker 下可用。
 * 迭代 1 切片 2 合并后 dev 部署曾因 migrate 角色缺 IdGenerator 失败，本测试守住这一点。
 * MigrateRunner 会 System.exit，这里用 mock 替换。
 *
 * <p>并行开发期的测试替身（类名 PendingI*Stubs*，放在 app 测试源码根包、会被所有 @SpringBootTest 扫到）在本测试中排除：
 * 否则替身会补上生产缺失的 Bean，CI 看不出“合并后 main 起不来”（迭代 3 PR #43 合并后 deploy-dev 失败即此原因）。
 */
@SpringBootTest(properties = "management.server.port=0")
@ActiveProfiles({"migrate", "test"})
@TypeExcludeFilters(MigrateProfileTest.ExcludePendingStubs.class)
class MigrateProfileTest {

    /** 排除并行期测试替身（含其嵌套类）。 */
    static final class ExcludePendingStubs extends TypeExcludeFilter {
        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
            String name = reader.getClassMetadata().getClassName();
            String simple = name.substring(name.lastIndexOf('.') + 1);
            return simple.startsWith("PendingI") && simple.contains("Stubs");
        }

        @Override
        public boolean equals(Object o) {
            return o != null && o.getClass() == getClass();
        }

        @Override
        public int hashCode() {
            return getClass().hashCode();
        }
    }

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
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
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
