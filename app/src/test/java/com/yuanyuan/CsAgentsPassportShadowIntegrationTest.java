package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CsSettingsApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffDirectoryApi;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/** 客服自动分派在 PASSPORT 模式下由影子账号状态驱动（CaseSlaService.usable 读本地 admin_account.status）。 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.auth.staff-mode=PASSPORT",
            "shop.passport.issuer=http://127.0.0.1:1/unused",
            "shop.passport.client-id=shopping-admin",
            "shop.passport.client-secret=test-secret"
        })
@ActiveProfiles({"web", "test"})
class CsAgentsPassportShadowIntegrationTest {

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
    PassportApi passport;

    @Autowired
    StaffDirectoryApi directory;

    @Autowired
    CsSettingsApi settings;

    @Autowired
    OpsCaseApi ops;

    @Autowired
    BuyerCaseApi buyerCases;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext ctx;

    @Test
    void shadowAccountStatusDecidesWhoGetsAssigned() throws Exception {
        String sub = UUID.randomUUID().toString();
        PassportMember active = member(sub, true);
        long staff = directory.applyMember(active).accountId();
        ops.saveQueue(
                new OpsCaseApi.QueueDto("GENERAL", "咨询", List.of("INQUIRY"), "ROUND_ROBIN", Map.of(), true), staff);
        settings.saveMembers("GENERAL", List.of(staff), staff);
        settings.heartbeat(staff);

        String first = inquiry();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(assignee(first)).contains(staff));

        // Passport 里停用 -> 影子账号 DISABLED -> 不再被分派
        directory.applyMember(member(sub, false));
        String second = inquiry();
        Thread.sleep(500);
        sweep();
        assertThat(assignee(second)).isEmpty();
    }

    PassportMember member(String sub, boolean enabled) {
        return new PassportMember(
                sub, "agent", "agent-" + sub + "@staff.test", "Agent", enabled, "ACTIVE", null, List.of("cs"), null);
    }

    String inquiry() {
        return buyerCases
                .createInquiry(new BuyerCaseApi.CreateInquiryCommand(
                        "req-" + UUID.randomUUID(), 8101L, "OTHER", null, "help", "help please"))
                .caseNo();
    }

    Optional<Long> assignee(String caseNo) {
        return jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                .param(caseNo)
                .query(Long.class)
                .optional();
    }

    void sweep() throws Exception {
        Class<?> type = Class.forName("com.yuanyuan.cs.application.CaseSlaService");
        Method m = type.getDeclaredMethod("assignPending", int.class);
        m.setAccessible(true);
        m.invoke(ctx.getBean(type), 200);
    }
}
