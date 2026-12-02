package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.application.AgentTestAccess;
import com.yuanyuan.agent.application.DailyDigestService;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.report.api.OpsDashboardApi;
import com.yuanyuan.user.api.AdminAccountApi;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 每日经营摘要邮件（平台 SPI 计划 N3，设计变更 platform-spi #556–#560）：MySQL + Redis + Mailpit（真实 SMTP），Claude 接入包从 zip 加载、
 * 模型服务是进程内桩 {@link ClaudeApiStub}。经营汇总、低库存、收件箱与动作记录按 SQL 造；收件人是经后台接口建的员工。
 *
 * <ul>
 *   <li>{@code digestIsScheduledDailyAt7InLosAngeles}：任务 cron 07:00、时区洛杉矶，汇总前一业务日；
 *   <li>{@code flagOffSendsNothing}：开关默认关闭，不发；
 *   <li>{@code digestNumbersMatchReportApi}：邮件变量里的 GMV、订单数、支付成功率、退款率等与同一时刻 {@link OpsDashboardApi#metrics} 逐项相等，
 *       Mailpit 收到的正文含这些数字；持有 agent:inbox-all 的员工收到、没有的（如只有 agent:inbox 的客服）收不到；同一天重跑不重复发信；
 *   <li>{@code aiUnavailableSendsNumbersOnly}：模型服务 500 → 邮件照发，只含数字与「未生成解读」；
 *   <li>{@code aiNumbersMustBeGrounded}：桩返回的解读里有输入中没有的数字 → 解读被丢弃；
 *   <li>{@code groundedCommentaryIsIncluded}：只用输入数字的解读写进邮件（证明提示词登记与守卫都通过，丢弃用例不是因为调用根本没发出去）。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DailyDigestIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final AtomicLong IDS = new AtomicLong(94_000_000L);
    static final String OPS_EMAIL = "n3-digest-ops@example.test";
    static final String CS_EMAIL = "n3-digest-cs@example.test";
    static final String NO_AI = "No AI commentary this time";

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        MAILPIT.start();
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:N3_TEST_ANTHROPIC_KEY");
        r.add("N3_TEST_ANTHROPIC_KEY", () -> "sk-ant-n3-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    ApplicationContext ctx;

    @Autowired
    DailyDigestService digest;

    @Autowired
    OpsDashboardApi dashboard;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    final JsonMapper json = JsonMapper.builder().build();
    LocalDate yesterday;

    @BeforeAll
    void seed() {
        yesterday = digest.previousBusinessDay();
        // 持有 agent:inbox-all 的自营运营（预置角色 2）与只有 agent:inbox（客服类范围，变更 5-#795）的客服（预置角色 4）
        accounts.createAccount(new AdminAccountApi.CreateAccountCommand(OPS_EMAIL, "Digest Ops", Set.of(2L), 1L));
        accounts.createAccount(new AdminAccountApi.CreateAccountCommand(CS_EMAIL, "Digest Cs", Set.of(4L), 1L));

        jdbc.sql(
                        "INSERT INTO report_daily_seller_category (biz_date, seller_id, category_id, biz_code, paid_orders,"
                                + " paid_units, gmv, paid_amount, refund_amount, buyers, currency, updated_at)"
                                + " VALUES (?, 1, 0, 'self.vsmall.2c', 3, 5, 1234.50, 1180.25, 59.01, 2, 'USD', UTC_TIMESTAMP(3))")
                .param(yesterday)
                .update();
        // 低于默认预警阈值（10）的库存行
        jdbc.sql(
                        "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective,"
                                + " safety_stock, in_stock, version, created_at, updated_at)"
                                + " VALUES (?, 1, 940001, 940101, 1, 2, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .param(IDS.incrementAndGet())
                .update();
        LocalDateTime inDay = yesterday
                .atTime(12, 0)
                .atZone(java.time.ZoneId.of("America/Los_Angeles"))
                .withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
        long run1 = run("EXECUTED", 1, inDay);
        long run2 = run("PENDING", 0, null);
        inbox(run1, "EXECUTED", "NOTICE", inDay);
        inbox(run2, "PREPARED", "PENDING", inDay);
    }

    long run(String status, int auto, LocalDateTime executedAt) {
        long id = IDS.incrementAndGet();
        jdbc.sql("INSERT INTO agt_action_run (id, action_code, biz_code, idempotency_key, source, input_json, level,"
                        + " policy_level, status, auto_executed, executed_by, executed_at, created_at, updated_at)"
                        + " VALUES (?, 'product.title.update', 'self.vsmall.2c', ?, 'ROLE:editor', '{}', 'L2', 'L2', ?, ?, ?, ?,"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(id, "n3-" + id, status, auto, executedAt == null ? null : 0L, executedAt)
                .update();
        return id;
    }

    void inbox(long runId, String type, String status, LocalDateTime createdAt) {
        jdbc.sql(
                        "INSERT INTO agt_inbox_item (id, run_id, action_code, biz_code, type, status, level, created_at, updated_at)"
                                + " VALUES (?, ?, 'product.title.update', 'self.vsmall.2c', ?, ?, 'L1', ?, ?)")
                .params(IDS.incrementAndGet(), runId, type, status, createdAt, createdAt)
                .update();
    }

    @BeforeEach
    void defaults() {
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.responder(null);
        flag("agent.daily-digest", true);
        flag("agent.daily-digest.ai", false);
        flag("agent.ai", false);
    }

    @AfterAll
    void stopStub() {
        STUB.close();
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
        sysConfig.invalidate();
    }

    @Test
    void digestIsScheduledDailyAt7InLosAngeles() throws Exception {
        String[] s = AgentTestAccess.dailyDigestSchedule();
        // C0-4（cn-#2）：时区写成站点业务日时区的占位符，美国站解析后仍是洛杉矶
        assertThat(s[1]).isEqualTo("${shop.site.business-zone}");
        s[1] = ctx.getEnvironment().resolvePlaceholders(s[1]);
        assertThat(s).containsExactly("0 0 7 * * *", "America/Los_Angeles", "agent.daily-digest");
        Class<?> job = Class.forName("com.yuanyuan.agent.application.DailyDigestJob");
        Method m = job.getMethod("run");
        Scheduled sch = m.getAnnotation(Scheduled.class);
        assertThat(sch.cron()).isEqualTo("0 0 7 * * *");
        assertThat(ctx.getEnvironment().resolvePlaceholders(sch.zone())).isEqualTo("America/Los_Angeles");
        assertThat(job.getAnnotation(org.springframework.context.annotation.Profile.class)
                        .value())
                .containsExactly("worker");
        assertThat(digest.previousBusinessDay())
                .isEqualTo(LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"))
                        .minusDays(1));
    }

    @Test
    void flagOffSendsNothing() throws Exception {
        flag("agent.daily-digest", false);
        LocalDate day = yesterday.minusDays(10);

        DailyDigestService.Run r = AgentTestAccess.runDailyDigest(ctx, day);

        assertThat(r.enabled()).isFalse();
        assertThat(r.sent()).isZero();
        assertThat(mails(OPS_EMAIL, day)).isEmpty();
    }

    @Test
    void digestNumbersMatchReportApi() throws Exception {
        DailyDigestService.Run r = AgentTestAccess.runDailyDigest(ctx, yesterday);
        OpsDashboardApi.Period p = dashboard.metrics(yesterday, 1L).today();
        OpsDashboardApi.Period w = dashboard.metrics(yesterday, 1L).last7Days();
        Map<String, String> v = r.variables();

        assertThat(v.get("gmv")).isEqualTo(DigestNumbers.money(p.gmv())).isEqualTo("$1,234.50");
        assertThat(v.get("paidAmount"))
                .isEqualTo(DigestNumbers.money(p.paidAmount()))
                .isEqualTo("$1,180.25");
        assertThat(v.get("paidOrders"))
                .isEqualTo(String.valueOf(p.paidOrders()))
                .isEqualTo("3");
        assertThat(v.get("buyers")).isEqualTo(String.valueOf(p.buyers()));
        assertThat(v.get("refundAmount"))
                .isEqualTo(DigestNumbers.money(p.refundAmount()))
                .isEqualTo("$59.01");
        assertThat(v.get("refundRate")).isEqualTo(DigestNumbers.percent(p.refundRate()));
        assertThat(v.get("paySuccessRate")).isEqualTo(DigestNumbers.percent(p.paySuccessRate()));
        assertThat(v.get("last7Gmv")).isEqualTo(DigestNumbers.money(w.gmv()));
        assertThat(v.get("last7PaidOrders")).isEqualTo(String.valueOf(w.paidOrders()));
        assertThat(v.get("lowStockCount")).isEqualTo("1");
        assertThat(v.get("lowStockOffers")).isEqualTo("940001 (2)");
        assertThat(v.get("inboxPending")).isEqualTo("1");
        assertThat(v.get("inboxCreated")).isEqualTo("1");
        assertThat(v.get("actionsAutoExecuted")).isEqualTo("1");
        assertThat(v.get("actionsApproved")).isEqualTo("0");
        assertThat(v.get("supplyExceptionsOpen")).isEqualTo("0");
        assertThat(r.interpretation()).isFalse();
        assertThat(r.aiOutcome()).isEqualTo("DISABLED");

        List<String> bodies = awaitMails(OPS_EMAIL, yesterday, 1);
        assertThat(bodies).hasSize(1);
        assertThat(bodies.getFirst())
                .contains("GMV: $1,234.50")
                .contains("Paid orders: 3")
                .contains("Refunds: $59.01")
                .contains("Refund rate: " + v.get("refundRate"))
                .contains("Payment success rate: " + v.get("paySuccessRate"))
                .contains("Stock rows below the low-stock threshold: 1")
                .contains("Waiting for your approval (now): 1")
                .contains("Executed automatically: 1")
                .contains(NO_AI)
                .contains("/agent/inbox");
        assertThat(mails(CS_EMAIL, yesterday))
                .as("没有 agent:inbox-all 的员工（客服只有客服类范围）不收")
                .isEmpty();

        // 同一天重跑：requestId 相同，不重复发信
        AgentTestAccess.runDailyDigest(ctx, yesterday);
        Thread.sleep(1000);
        assertThat(mails(OPS_EMAIL, yesterday)).hasSize(1);
    }

    @Test
    void aiUnavailableSendsNumbersOnly() throws Exception {
        flag("agent.daily-digest.ai", true);
        flag("agent.ai", true);
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        int before = STUB.messageRequests().size();
        LocalDate day = yesterday.minusDays(1);

        DailyDigestService.Run r = AgentTestAccess.runDailyDigest(ctx, day);

        assertThat(STUB.messageRequests().size()).as("请求确实发给了模型").isGreaterThan(before);
        assertThat(r.interpretation()).isFalse();
        assertThat(r.aiOutcome()).isNotEqualTo("OK");
        assertThat(awaitMails(OPS_EMAIL, day, 1))
                .singleElement()
                .satisfies(b -> assertThat(b).contains(NO_AI).contains("GMV: $0.00"));
    }

    @Test
    void aiNumbersMustBeGrounded() throws Exception {
        flag("agent.daily-digest.ai", true);
        flag("agent.ai", true);
        STUB.responder(body -> "{\"highlights\":[\"GMV grew to $999.99\"],\"risks\":[]}");
        int before = STUB.messageRequests().size();
        LocalDate day = yesterday.minusDays(2);

        DailyDigestService.Run r = AgentTestAccess.runDailyDigest(ctx, day);

        assertThat(STUB.messageRequests().size()).isGreaterThan(before);
        assertThat(r.aiOutcome()).isEqualTo("UNGROUNDED");
        assertThat(r.interpretation()).isFalse();
        assertThat(awaitMails(OPS_EMAIL, day, 1))
                .singleElement()
                .satisfies(b -> assertThat(b).contains(NO_AI).doesNotContain("999.99"));
    }

    @Test
    void groundedCommentaryIsIncluded() throws Exception {
        flag("agent.daily-digest.ai", true);
        flag("agent.ai", true);
        STUB.responder(body -> "{\"highlights\":[\"No sales: GMV was $0.00 with 0 paid orders.\"],"
                + "\"risks\":[\"1 item waits for approval in the AI inbox.\"]}");
        LocalDate day = yesterday.minusDays(3);

        DailyDigestService.Run r = AgentTestAccess.runDailyDigest(ctx, day);

        assertThat(r.aiOutcome()).isEqualTo("OK");
        assertThat(r.interpretation()).isTrue();
        String outcome = jdbc.sql("SELECT outcome FROM agt_ai_call WHERE prompt_code = 'daily-digest'"
                        + " ORDER BY created_at DESC, id DESC LIMIT 1")
                .query(String.class)
                .single();
        assertThat(outcome).isEqualTo("OK");
        assertThat(awaitMails(OPS_EMAIL, day, 1))
                .singleElement()
                .satisfies(b -> assertThat(b)
                        .contains("No sales: GMV was $0.00 with 0 paid orders.")
                        .contains("1 item waits for approval in the AI inbox.")
                        .doesNotContain(NO_AI));
    }

    @Test
    void configuredRecipientListOverridesPermissionHolders() throws Exception {
        long csId = jdbc.sql("SELECT id FROM admin_account WHERE login_email = ?")
                .param(CS_EMAIL)
                .query(Long.class)
                .single();
        config("agent.daily-digest.recipients", csId + ", 999999999");
        LocalDate day = yesterday.minusDays(4);
        try {
            DailyDigestService.Run r = AgentTestAccess.runDailyDigest(ctx, day);

            assertThat(r.sent()).isEqualTo(1);
            assertThat(awaitMails(CS_EMAIL, day, 1)).hasSize(1);
            assertThat(mails(OPS_EMAIL, day)).as("名单之外的人不收").isEmpty();
        } finally {
            config("agent.daily-digest.recipients", "");
        }
    }

    void config(String key, String value) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        sysConfig.invalidate();
    }

    // ---------------------------------------------------------------- Mailpit

    List<String> awaitMails(String to, LocalDate day, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        List<String> out = mails(to, day);
        while (out.size() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(300);
            out = mails(to, day);
        }
        return out;
    }

    /** 发给 to、主题含业务日的邮件正文（纯文本）。 */
    List<String> mails(String to, LocalDate day) throws Exception {
        String q = URLEncoder.encode("to:\"" + to + "\" subject:\"" + day + "\"", StandardCharsets.UTF_8);
        JsonNode list = json.readTree(get("/api/v1/search?query=" + q));
        List<String> out = new ArrayList<>();
        for (JsonNode m : list.path("messages")) {
            JsonNode msg = json.readTree(get("/api/v1/message/" + m.get("ID").asString()));
            out.add(msg.path("Text").asString());
        }
        return out;
    }

    String get(String path) throws Exception {
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(
                                        "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .body();
    }
}
