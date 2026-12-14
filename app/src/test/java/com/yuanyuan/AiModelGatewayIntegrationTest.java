package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.agent.api.AiBatchCommand;
import com.yuanyuan.agent.api.AiBatchItemResult;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.api.AiTurn;
import com.yuanyuan.agent.api.PiiMode;
import com.yuanyuan.agent.application.AgentTestAccess;
import com.yuanyuan.common.BizException;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.events.agent.AiBatchCompleted;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI 模型网关（平台 SPI 计划 N1，设计变更 platform-spi #504–#509），MySQL + Redis，Claude 接入包从正式产物 zip 加载（target/payment-plugins），
 * 模型服务是进程内本地桩 {@link ClaudeApiStub}（不调用真实接口，不需要 key）：
 *
 * <ul>
 *   <li>{@code flagOffNoCall}：开关默认关闭，返回 AGT_AI_DISABLED，桩收不到请求；
 *   <li>{@code everyCallAudited}：一次成功调用一行审计，模型、提示词版本、输入哈希、费用 = token × 单价，不存原文；请求带 schema、缓存标记与回落；
 *   <li>{@code piiVariableBlocked}：姓名、邮箱、电话、地址四类各拦一次，桩收不到请求，审计 PII_BLOCKED；
 *   <li>{@code overBudgetRejected}：月预算 0.01 美元，第一次调用后累计超额，第二次 AGT_AI_BUDGET_EXHAUSTED、桩没收到第二次请求、审计 BUDGET_EXHAUSTED；
 *   <li>拒答、输出不符合 schema、提供方故障、轻任务档模型取 sys_config、批量（按 customId 对应、半价入账、AiBatchCompleted）。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AiModelGatewayIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final BizContext BIZ = BizContext.of("self.vsmall.2c");
    static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\","
            + "\"enum\":[\"refund\",\"where_is_my_order\"]},\"score\":{\"type\":\"integer\"}},"
            + "\"required\":[\"label\",\"score\"],\"additionalProperties\":false}";

    @DynamicPropertySource
    static void claude(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:N1_TEST_ANTHROPIC_KEY");
        r.add("N1_TEST_ANTHROPIC_KEY", () -> "sk-ant-n1-test-not-a-real-key");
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

        @Bean
        BatchEvents batchEvents() {
            return new BatchEvents();
        }
    }

    public static class BatchEvents {
        final List<AiBatchCompleted> received = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(AiBatchCompleted e) {
            received.add(e);
        }
    }

    @Autowired
    AiCompletionApi ai;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    @Autowired
    SpiInvoker spi;

    @Autowired
    BatchEvents batchEvents;

    @Autowired
    com.yuanyuan.agent.infrastructure.AgentRepository agentRepo;

    @BeforeAll
    void registerPrompt() throws Exception {
        byte[] content;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("prompts/n1-test/v1.md")) {
            content = in.readAllBytes();
        }
        jdbc.sql("""
                        INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at)
                        VALUES (1, 'n1-test', 1, ?, 'N1 integration test', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").param(sha256(content)).update();
        // 本类按 N1 的 STANDARD = Opus 5.5 单价断言网关的计价、审计与预算；缺省值已按总控决定 X2-3 改为 Sonnet 5.5
        // （V202612229349，SelectionPipelineIntegrationTest#standardTierDefaultsToSonnet 核对），这里把档位固定回 Opus，断言不变。
        config("agent.ai.model.standard", "claude-opus-5-5");
    }

    @AfterAll
    void stopStub() {
        STUB.close();
    }

    @BeforeEach
    void defaults() {
        STUB.mode(ClaudeApiStub.Mode.OK);
    }

    static Map<String, String> variables(String note) {
        return Map.of("orderNo", "202611180001", "status", "SHIPPED", "state", "CA", "note", note);
    }

    static AiCallCommand call(String tier, Map<String, String> variables) {
        return new AiCallCommand(BIZ, "cs", "ticket-triage", "n1-test", 1, variables, Optional.of(SCHEMA), tier);
    }

    void flag(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'agent.ai'")
                .param(on ? 1 : 0)
                .update();
        flags.invalidate();
    }

    void config(String key, String value) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        sysConfig.invalidate();
    }

    long calls() {
        return jdbc.sql("SELECT COUNT(*) FROM agt_ai_call").query(Long.class).single();
    }

    Map<String, Object> lastCall() {
        return jdbc.sql("SELECT * FROM agt_ai_call ORDER BY created_at DESC, id DESC LIMIT 1")
                .query()
                .singleRow();
    }

    static BizException bizError(Runnable r) {
        BizException e = catchThrowableOfType(BizException.class, r::run);
        assertThat(e).as("expected BizException").isNotNull();
        return e;
    }

    @Test
    @Order(0)
    void claudePackageIsLoadedFromItsZip() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("ai-claude"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(p.critical()).isFalse();
                });
    }

    @Test
    @Order(1)
    void flagOffNoCall() {
        assertThat(jdbc.sql("SELECT enabled FROM feature_flag WHERE flag_key = 'agent.ai'")
                        .query(Integer.class)
                        .single())
                .as("agent.ai is seeded off")
                .isZero();
        BizException e = bizError(() -> ai.complete(call("STANDARD", variables("Where is my desk?"))));
        assertThat(e.code()).isEqualTo("AGT_AI_DISABLED");
        assertThat(STUB.requests()).isEmpty();
        assertThat(calls()).isZero();
        flag(true);
    }

    @Test
    @Order(2)
    void everyCallAudited() {
        long before = calls();
        AiCallResult r = ai.complete(call("STANDARD", variables("Where is my desk?")));
        assertThat(r.outcome()).isEqualTo(AiOutcome.OK);
        assertThat(r.text()).isEqualTo(ClaudeApiStub.OK_TEXT);
        assertThat(r.model()).isEqualTo("claude-opus-5-5");
        // 1200 × $4/M + 300 × $20/M（sys_config 单价）
        BigDecimal expected = new BigDecimal("4.00")
                .multiply(BigDecimal.valueOf(1200))
                .add(new BigDecimal("20.00").multiply(BigDecimal.valueOf(300)))
                .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
        assertThat(r.costUsd()).isEqualByComparingTo(expected);

        assertThat(calls()).isEqualTo(before + 1);
        Map<String, Object> row = lastCall();
        assertThat(row.get("id")).isEqualTo(r.callId());
        assertThat(row.get("model")).isEqualTo("claude-opus-5-5");
        assertThat(row.get("prompt_code")).isEqualTo("n1-test");
        assertThat(row.get("prompt_version")).isEqualTo(1);
        assertThat(row.get("biz_code")).isEqualTo("self.vsmall.2c");
        assertThat(row.get("role")).isEqualTo("cs");
        assertThat(row.get("provider_code")).isEqualTo("claude");
        assertThat(row.get("outcome")).isEqualTo("OK");
        assertThat((BigDecimal) row.get("cost_usd")).isEqualByComparingTo(expected);
        assertThat(row.get("input_tokens")).isEqualTo(1200L);
        assertThat(row.get("output_tokens")).isEqualTo(300L);
        String rendered = "You are the order desk assistant for VS Mall. Classify the request and answer briefly.\n"
                + "=== user ===\nOrder 202611180001 is SHIPPED (ship-to state CA). Request: Where is my desk?";
        assertThat(row.get("input_hash")).isEqualTo(sha256(rendered.getBytes(StandardCharsets.UTF_8)));
        assertThat(row.get("output_hash")).isEqualTo(sha256(ClaudeApiStub.OK_TEXT.getBytes(StandardCharsets.UTF_8)));
        // 审计只存哈希：表里没有提示词与输出原文
        assertThat(row.values())
                .noneMatch(v -> v instanceof String s && (s.contains("Where is my desk") || s.contains("refund")));

        ClaudeApiStub.Request sent = STUB.messageRequests().getLast();
        assertThat(sent.headers().get("authorization")).isEqualTo("Bearer sk-ant-n1-test-not-a-real-key");
        assertThat(sent.body())
                .contains("\"model\":\"claude-opus-5-5\"")
                .contains("\"cache_control\"")
                .contains("\"json_schema\"")
                .contains("\"fallbacks\":\"default\"")
                .contains("Where is my desk?");
        BigDecimal spent = jdbc.sql("SELECT spent_usd FROM agt_ai_budget_month WHERE scope = 'TOTAL'")
                .query(BigDecimal.class)
                .single();
        assertThat(spent).isEqualByComparingTo(expected);
        assertThat(jdbc.sql("SELECT spent_usd FROM agt_ai_budget_month WHERE scope = 'ROLE:cs'")
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(expected);
    }

    @Test
    @Order(3)
    void piiVariableBlocked() {
        Map<String, Map<String, String>> cases = Map.of(
                "NAME", Map.of("orderNo", "1", "status", "S", "state", "CA", "note", "x", "buyerName", "Jane Doe"),
                "EMAIL", variables("please email jane.doe@example.com"),
                "PHONE", variables("call me at (415) 555-0123"),
                "ADDRESS", variables("deliver to 1600 Amphitheatre Pkwy instead"));
        int sentBefore = STUB.requests().size();
        cases.forEach((kind, vars) -> {
            long before = calls();
            BizException e = bizError(() -> ai.complete(call("LIGHT", vars)));
            assertThat(e.code()).as(kind).isEqualTo("AGT_PII_IN_PROMPT");
            assertThat(e.details()).as(kind).containsEntry("kind", kind);
            assertThat(calls()).as(kind).isEqualTo(before + 1);
            Map<String, Object> row = lastCall();
            assertThat(row.get("outcome")).as(kind).isEqualTo("PII_BLOCKED");
            assertThat(row.get("error_kind")).as(kind).isEqualTo("PII:" + kind);
        });
        assertThat(STUB.requests()).as("nothing reaches the model").hasSize(sentBefore);
    }

    @Test
    @Order(4)
    void refusalAndInvalidOutputAreResultsNotErrors() {
        STUB.mode(ClaudeApiStub.Mode.REFUSAL);
        AiCallResult refused = ai.complete(call("STANDARD", variables("Where is my desk?")));
        assertThat(refused.outcome()).isEqualTo(AiOutcome.REFUSED);
        assertThat(lastCall().get("outcome")).isEqualTo("REFUSED");

        STUB.mode(ClaudeApiStub.Mode.INVALID);
        AiCallResult invalid = ai.complete(call("STANDARD", variables("Where is my desk?")));
        assertThat(invalid.outcome()).isEqualTo(AiOutcome.INVALID_OUTPUT);
        assertThat(invalid.ok()).isFalse();
        assertThat(lastCall().get("outcome")).isEqualTo("INVALID_OUTPUT");
        assertThat((BigDecimal) lastCall().get("cost_usd")).isPositive();
    }

    @Test
    @Order(5)
    void providerFailureIsAuditedAndReportedAsUnavailable() {
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        BizException e = bizError(() -> ai.complete(call("STANDARD", variables("Where is my desk?"))));
        assertThat(e.code()).isEqualTo("AGT_AI_UNAVAILABLE");
        Map<String, Object> row = lastCall();
        assertThat(row.get("outcome")).isEqualTo("FAILED");
        assertThat(row.get("error_kind")).isEqualTo("RETRYABLE");

        // 批量提交前先落批次行（全局 review 2026-12-13 M3）：提供方失败时该行置 FAILED、不轮询
        BizException batchError = bizError(() -> ai.submitBatch(new AiBatchCommand(
                BIZ,
                "cs",
                "ticket-triage",
                "m3-failed-batch",
                "n1-test",
                1,
                Optional.of(SCHEMA),
                "LIGHT",
                256,
                null,
                List.of(new AiBatchCommand.Item("f-1", variables("refund please"))))));
        assertThat(batchError.code()).isEqualTo("AGT_AI_UNAVAILABLE");
        assertThat(jdbc.sql("SELECT status FROM agt_ai_batch WHERE purpose = 'm3-failed-batch'")
                        .query(String.class)
                        .list())
                .containsExactly("FAILED");
    }

    @Test
    @Order(6)
    void lightTierUsesTheModelFromSysConfigWithoutFallbacks() {
        config("agent.ai.model.light", "claude-haiku-5-5");
        AiCallResult r = ai.complete(call("LIGHT", variables("Where is my desk?")));
        assertThat(r.model()).isEqualTo("claude-haiku-5-5");
        assertThat(r.costUsd()).isEqualByComparingTo("0.000270");
        assertThat(STUB.messageRequests().getLast().body())
                .contains("\"model\":\"claude-haiku-5-5\"")
                .doesNotContain("\"fallbacks\"");
    }

    @Test
    @Order(7)
    void batchResultsMatchByCustomIdAtHalfPrice() {
        long batchId = ai.submitBatch(new AiBatchCommand(
                BIZ,
                "cs",
                "ticket-triage",
                "n1-test-batch",
                "n1-test",
                1,
                Optional.of(SCHEMA),
                "LIGHT",
                256,
                null,
                List.of(
                        new AiBatchCommand.Item("t-1", variables("refund please")),
                        new AiBatchCommand.Item("t-2", variables("where is it")))));
        BizException notEnded = bizError(() -> ai.batchResults(batchId));
        assertThat(notEnded.code()).isEqualTo("AGT_AI_BATCH_NOT_ENDED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM agt_ai_call WHERE batch_id = ? AND outcome = 'PENDING'")
                        .param(batchId)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);

        // 首次轮询在提交 1 分钟后：提前到过去（不用「现在」：容器与 JVM 的时钟差可能让行还没到期）
        jdbc.sql("UPDATE agt_ai_batch SET next_poll_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id = ?")
                .param(batchId)
                .update();
        assertThat(AgentTestAccess.pollDueBatches(ai))
                .as("first poll: still in progress")
                .isZero();
        assertThat(jdbc.sql("SELECT poll_count FROM agt_ai_batch WHERE id = ?")
                        .param(batchId)
                        .query(Integer.class)
                        .single())
                .as("first poll happened")
                .isEqualTo(1);
        jdbc.sql("UPDATE agt_ai_batch SET next_poll_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id = ?")
                .param(batchId)
                .update();
        assertThat(AgentTestAccess.pollDueBatches(ai)).as("second poll: ended").isEqualTo(1);
        assertThat(AgentTestAccess.pollDueBatches(ai))
                .as("ended batches are not polled again")
                .isZero();

        assertThat(batchEvents.received).singleElement().satisfies(e -> {
            assertThat(e.bizNo()).isEqualTo(String.valueOf(batchId));
            assertThat(e.purpose()).isEqualTo("n1-test-batch");
            assertThat(e.succeeded()).isEqualTo(2);
            assertThat(e.failed()).isZero();
            assertThat(e.bizCode()).isEqualTo("self.vsmall.2c");
        });
        List<AiBatchItemResult> results = ai.batchResults(batchId);
        assertThat(results).extracting(AiBatchItemResult::customId).containsExactlyInAnyOrder("t-1", "t-2");
        assertThat(results).allSatisfy(item -> {
            assertThat(item.outcome()).isEqualTo(AiOutcome.OK);
            assertThat(item.text()).isEqualTo(ClaudeApiStub.OK_TEXT);
        });
        // 每条 (100 × 0.10 + 20 × 0.50) / 1M × 0.5 = 0.00001
        assertThat(jdbc.sql("SELECT cost_usd FROM agt_ai_call WHERE batch_id = ?")
                        .param(batchId)
                        .query(BigDecimal.class)
                        .list())
                .hasSize(2)
                .allSatisfy(c -> assertThat(c).isEqualByComparingTo("0.000010"));
    }

    @Test
    @Order(8)
    void overBudgetRejected() {
        jdbc.sql("DELETE FROM agt_ai_budget_month").update();
        config("agent.ai.monthly-budget-usd", "0.01");
        try {
            AiCallResult first = ai.complete(call("STANDARD", variables("Where is my desk?")));
            assertThat(first.outcome()).isEqualTo(AiOutcome.OK);
            assertThat(first.costUsd()).isGreaterThan(new BigDecimal("0.01"));
            int sent = STUB.messageRequests().size();

            BizException e = bizError(() -> ai.complete(call("STANDARD", variables("Where is my desk?"))));
            assertThat(e.code()).isEqualTo("AGT_AI_BUDGET_EXHAUSTED");
            assertThat(e.getMessage()).isEqualTo("The AI budget for this month has been used up.");
            assertThat(STUB.messageRequests())
                    .as("the stub never sees the second call")
                    .hasSize(sent);
            Map<String, Object> row = lastCall();
            assertThat(row.get("outcome")).isEqualTo("BUDGET_EXHAUSTED");
            assertThat(row.get("error_kind")).isEqualTo("TOTAL");
            assertThat((BigDecimal) row.get("cost_usd")).isZero();
        } finally {
            config("agent.ai.monthly-budget-usd", "200");
        }
    }

    // ---- b2b-#21：对话历史与个人信息模式 ----

    static final List<AiTurn> HISTORY = List.of(
            new AiTurn(AiTurn.Role.USER, "Hi, do you make enamel pins?"),
            new AiTurn(AiTurn.Role.ASSISTANT, "Yes, we do. What quantity do you need?"));

    static AiCallCommand chat(
            String skill, String role, Map<String, String> vars, List<AiTurn> history, PiiMode mode, Set<String> pub) {
        return new AiCallCommand(
                BIZ, role, skill, "n1-test", 1, vars, Optional.of(SCHEMA), "STANDARD", 0, null, history, mode, pub);
    }

    static AiCallCommand reply(Map<String, String> vars, List<AiTurn> history) {
        return chat("b2b-chat-reply", "b2b-chat", vars, history, PiiMode.CONVERSATION, Set.of());
    }

    @Test
    @Order(9)
    void historyGoesBeforeTheRenderedUserMessageAndIntoTheHash() throws Exception {
        Map<String, String> vars = variables("About 500 pcs");
        ai.complete(call("STANDARD", vars));
        String plainHash = (String) lastCall().get("input_hash");

        ai.complete(reply(vars, HISTORY));
        JsonNode messages = JsonMapper.builder()
                .build()
                .readTree(STUB.messageRequests().getLast().body())
                .get("messages");
        assertThat(messages).hasSize(3);
        assertThat(messages.get(0).get("role").asString()).isEqualTo("user");
        assertThat(messages.get(0).toString()).contains("do you make enamel pins");
        assertThat(messages.get(1).get("role").asString()).isEqualTo("assistant");
        assertThat(messages.get(1).toString()).contains("What quantity do you need");
        assertThat(messages.get(2).get("role").asString()).isEqualTo("user");
        assertThat(messages.get(2).toString()).contains("About 500 pcs");
        String rendered = "You are the order desk assistant for VS Mall. Classify the request and answer briefly.\n"
                + "=== user ===\nOrder 202611180001 is SHIPPED (ship-to state CA). Request: About 500 pcs";
        String expected = rendered + "\n=== history ===\nUSER:"
                + HISTORY.get(0).text().length() + ":" + HISTORY.get(0).text() + "\nASSISTANT:"
                + HISTORY.get(1).text().length() + ":" + HISTORY.get(1).text();
        Map<String, Object> row = lastCall();
        assertThat(row.get("input_hash"))
                .isEqualTo(sha256(expected.getBytes(StandardCharsets.UTF_8)))
                .isNotEqualTo(plainHash);
        assertThat(plainHash).isEqualTo(sha256(rendered.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @Order(10)
    void emailInHistoryIsBlockedInBothModes() {
        List<AiTurn> dirty = List.of(
                new AiTurn(AiTurn.Role.USER, "mail me at buyer@example.com"), new AiTurn(AiTurn.Role.ASSISTANT, "ok"));
        int sent = STUB.requests().size();
        BizException e = bizError(() -> ai.complete(reply(variables("hello"), dirty)));
        assertThat(e.code()).isEqualTo("AGT_PII_IN_PROMPT");
        assertThat(e.details()).containsEntry("variable", "history.0").containsEntry("kind", "EMAIL");
        assertThat(lastCall().get("outcome")).isEqualTo("PII_BLOCKED");
        assertThat(STUB.requests()).hasSize(sent);
    }

    @Test
    @Order(11)
    void conversationModeLetsQuantitiesThroughButStrictStillBlocksThem() {
        String text = "We would like 500 totes to place an order";
        AiCallResult ok = ai.complete(reply(variables(text), List.of()));
        assertThat(ok.outcome()).isEqualTo(AiOutcome.OK);
        // 历史里同样放行
        assertThat(ai.complete(reply(variables("hello"), List.of(new AiTurn(AiTurn.Role.USER, text))))
                        .outcome())
                .isEqualTo(AiOutcome.OK);
        // 电话仍拦
        BizException phone = bizError(() -> ai.complete(reply(variables("call (415) 555-0123"), List.of())));
        assertThat(phone.details()).containsEntry("kind", "PHONE");
        // STRICT（含历史）仍把它当街道地址
        BizException strict = bizError(() -> ai.complete(call("STANDARD", variables(text))));
        assertThat(strict.code()).isEqualTo("AGT_PII_IN_PROMPT");
        assertThat(strict.details()).containsEntry("kind", "ADDRESS");
        BizException strictHistory = bizError(() -> ai.complete(chat(
                "b2b-chat-reply",
                "b2b-chat",
                variables("hello"),
                List.of(new AiTurn(AiTurn.Role.USER, text)),
                PiiMode.STRICT,
                Set.of())));
        assertThat(strictHistory.details()).containsEntry("kind", "ADDRESS");
    }

    @Test
    @Order(12)
    void conversationModeAndPublicVariablesOnlyForRegisteredSkills() {
        int sent = STUB.requests().size();
        // 未登记的技能与角色
        BizException other = bizError(() -> ai.complete(
                chat("ticket-triage", "cs", variables("hello"), List.of(), PiiMode.CONVERSATION, Set.of())));
        assertThat(other.code()).isEqualTo("AGT_PII_MODE_NOT_ALLOWED");
        BizException wrongRole = bizError(() -> ai.complete(
                chat("b2b-chat-reply", "cs", variables("hello"), List.of(), PiiMode.CONVERSATION, Set.of())));
        assertThat(wrongRole.code()).isEqualTo("AGT_PII_MODE_NOT_ALLOWED");
        // STRICT 下声明公开变量也要登记
        BizException pubStrict = bizError(() -> ai.complete(
                chat("ticket-triage", "cs", variables("hello"), List.of(), PiiMode.STRICT, Set.of("note"))));
        assertThat(pubStrict.code()).isEqualTo("AGT_PII_MODE_NOT_ALLOWED");
        // 登记的技能越权：总结技能没有公开变量，回复技能只有 catalog / kb
        BizException summaryPublic = bizError(() -> ai.complete(chat(
                "b2b-chat-summary", "b2b-chat", variables("hello"), List.of(), PiiMode.CONVERSATION, Set.of("kb"))));
        assertThat(summaryPublic.code()).isEqualTo("AGT_PII_MODE_NOT_ALLOWED");
        BizException replyPublic = bizError(() -> ai.complete(chat(
                "b2b-chat-reply", "b2b-chat", variables("hello"), List.of(), PiiMode.CONVERSATION, Set.of("note"))));
        assertThat(replyPublic.code()).isEqualTo("AGT_PII_MODE_NOT_ALLOWED");
        assertThat(STUB.requests()).hasSize(sent);
    }

    @Test
    @Order(13)
    void publicVariablesAreNotChecked() {
        // kb 是公开文本（带邮箱、电话、街道也放行）；模板不引用它，只验证守卫
        Map<String, String> vars = new java.util.HashMap<>(variables("hello"));
        vars.put("kb", "Contact sales@example.com or call (415) 555-0123; we ship from 12 Harbor Road.");
        assertThat(ai.complete(chat("b2b-chat-reply", "b2b-chat", vars, List.of(), PiiMode.CONVERSATION, Set.of("kb")))
                        .outcome())
                .isEqualTo(AiOutcome.OK);
        // 没声明公开就查
        BizException e = bizError(
                () -> ai.complete(chat("b2b-chat-reply", "b2b-chat", vars, List.of(), PiiMode.CONVERSATION, Set.of())));
        assertThat(e.details()).containsEntry("variable", "kb").containsEntry("kind", "EMAIL");
    }

    @Test
    @Order(14)
    void longHistoryCountsTowardsTheBudgetEstimate() {
        jdbc.sql("DELETE FROM agt_ai_budget_month").update();
        config("agent.ai.monthly-budget-usd", "0.01");
        try {
            List<AiTurn> longHistory = List.of(
                    new AiTurn(AiTurn.Role.USER, "word ".repeat(8000)),
                    new AiTurn(AiTurn.Role.ASSISTANT, "reply ".repeat(100)));
            int sent = STUB.requests().size();
            // 没有历史时预估远低于 0.01；历史约 10000 token × $4 / 百万 = 0.04 超额
            BizException e = bizError(() -> ai.complete(reply(variables("hello"), longHistory)));
            assertThat(e.code()).isEqualTo("AGT_AI_BUDGET_EXHAUSTED");
            assertThat(STUB.requests()).hasSize(sent);
            assertThat(lastCall().get("outcome")).isEqualTo("BUDGET_EXHAUSTED");
            assertThat(ai.complete(reply(variables("hello"), HISTORY)).outcome())
                    .isEqualTo(AiOutcome.OK);
        } finally {
            config("agent.ai.monthly-budget-usd", "200");
        }
    }

    @Test
    @Order(15)
    void registeredChatSkillMustUseItsTier() {
        // 回复技能固定 STANDARD；用 LIGHT 是编码错误
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ai.complete(new AiCallCommand(
                        BIZ,
                        "b2b-chat",
                        "b2b-chat-reply",
                        "n1-test",
                        1,
                        variables("hello"),
                        Optional.of(SCHEMA),
                        "LIGHT",
                        0,
                        null,
                        List.of(),
                        PiiMode.CONVERSATION,
                        Set.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 变更 iteration-5 #837：不带版本条件的累加直接加在行上，行不存在时返回 0。 */
    @Test
    @Order(16)
    void atomicBudgetAddAccumulatesWithoutAVersion() {
        java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 1, 1, 0, 0);
        try {
            agentRepo.ensureBudget("2026-01", "ROLE:atomic", new BigDecimal("5"), now);
            assertThat(agentRepo.addSpentAtomic(
                            "2026-01", "ROLE:atomic", new BigDecimal("0.25"), new BigDecimal("5"), now))
                    .isEqualTo(1);
            assertThat(agentRepo.addSpentAtomic(
                            "2026-01", "ROLE:atomic", new BigDecimal("0.50"), new BigDecimal("6"), now))
                    .isEqualTo(1);
            Map<String, Object> row = jdbc.sql(
                            "SELECT spent_usd, limit_usd, version FROM agt_ai_budget_month WHERE month = '2026-01' AND scope = 'ROLE:atomic'")
                    .query()
                    .singleRow();
            assertThat((BigDecimal) row.get("spent_usd")).isEqualByComparingTo("0.75");
            assertThat((BigDecimal) row.get("limit_usd")).isEqualByComparingTo("6");
            assertThat(((Number) row.get("version")).intValue()).isEqualTo(2);
            assertThat(agentRepo.addSpentAtomic("2026-01", "ROLE:missing", BigDecimal.ONE, BigDecimal.TEN, now))
                    .isZero();
        } finally {
            jdbc.sql("DELETE FROM agt_ai_budget_month WHERE month = '2026-01'").update();
        }
    }
}
