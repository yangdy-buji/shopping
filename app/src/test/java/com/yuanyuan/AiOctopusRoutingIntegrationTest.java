package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.agent.api.AiBatchCommand;
import com.yuanyuan.agent.api.AiBatchItemResult;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.application.AgentTestAccess;
import com.yuanyuan.channel.ai.infrastructure.OctopusCompletionClient;
import com.yuanyuan.common.BizException;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.mw.llm.R;
import com.yuanyuan.mw.llm.completion.CompletionBatchCall;
import com.yuanyuan.mw.llm.completion.CompletionBatchItemResult;
import com.yuanyuan.mw.llm.completion.CompletionBatchRef;
import com.yuanyuan.mw.llm.completion.CompletionBatchStatus;
import com.yuanyuan.mw.llm.completion.CompletionCall;
import com.yuanyuan.mw.llm.completion.CompletionErrors;
import com.yuanyuan.mw.llm.completion.CompletionPort;
import com.yuanyuan.mw.llm.completion.CompletionResponse;
import com.yuanyuan.mw.llm.completion.CompletionSignatures;
import com.yuanyuan.spi.BizContext;
import java.io.InputStream;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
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
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * AI 模型经 Octopus（变更 ao-#1）：2b 的 AI 绑定为 octopus（AI_PROVIDER_2B），2c 仍为 claude。Octopus 的 RPC 端口换成进程内假端口
 * （{@link OctopusCompletionClient} 以 @Primary 替换，不经 Pandora）：
 *
 * <ul>
 *   <li>2b 的调用经 Octopus：请求带签名的调用方、系统提示与缓存标记、schema、统计信息（不含变量原文）；审计 provider_code = octopus、按实际模型计价；
 *   <li>Octopus 的错误码（配额用完）→ 审计 FAILED（QUOTA_EXHAUSTED）+ AGT_AI_UNAVAILABLE；
 *   <li>2c 照旧经 claude 接入包（不进 Octopus）；
 *   <li>批量经 Octopus 提交、轮询、取结果，批次记 provider_code = octopus。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AiOctopusRoutingIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final String SECRET = "ao1-test-secret";
    static final BizContext B2B = BizContext.of("self.voyageseek.2b");
    static final BizContext RETAIL = BizContext.of("self.vsmall.2c");
    static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}},"
            + "\"required\":[\"label\"],\"additionalProperties\":false}";
    static final FakeOctopus OCTOPUS = new FakeOctopus();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("AI_PROVIDER_2B", () -> "octopus");
        r.add("OCTOPUS_SECRET_REF", () -> "env:AO1_TEST_OCTOPUS_SECRET");
        r.add("AO1_TEST_OCTOPUS_SECRET", () -> SECRET);
        r.add("OCTOPUS_APP_NAME", () -> "shopping-test");
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:AO1_TEST_ANTHROPIC_KEY");
        r.add("AO1_TEST_ANTHROPIC_KEY", () -> "sk-ant-ao1-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
    }

    /** 进程内的 Octopus：记录调用，按函数应答。 */
    static final class FakeOctopus implements CompletionPort {
        final List<CompletionCall> calls = new CopyOnWriteArrayList<>();
        final List<CompletionBatchCall> batches = new CopyOnWriteArrayList<>();
        volatile Function<CompletionCall, R<CompletionResponse>> complete =
                c -> R.success(response("claude-sonnet-5-5", "{\"label\":\"refund\"}"));

        @Override
        public R<CompletionResponse> complete(CompletionCall call) {
            calls.add(call);
            return complete.apply(call);
        }

        @Override
        public R<String> submitBatch(CompletionBatchCall call) {
            batches.add(call);
            return R.success("octo_batch_1");
        }

        @Override
        public R<CompletionBatchStatus> pollBatch(CompletionBatchRef ref) {
            return R.success(new CompletionBatchStatus(ref.getBatchId(), "ENDED", 0, 2, 0, 0, 0));
        }

        @Override
        public R<List<CompletionBatchItemResult>> batchResults(CompletionBatchRef ref) {
            return R.success(batches.getLast().getItems().stream()
                    .map(i -> new CompletionBatchItemResult(
                            i.getCustomId(),
                            "SUCCEEDED",
                            response("claude-haiku-5-5", "{\"label\":\"" + i.getCustomId() + "\"}"),
                            ""))
                    .toList());
        }
    }

    static CompletionResponse response(String model, String text) {
        CompletionResponse r = new CompletionResponse();
        r.setModel(model);
        r.setText(text);
        r.setStopReason("end_turn");
        r.setInputTokens(1000);
        r.setOutputTokens(100);
        return r;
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
        @Primary
        OctopusCompletionClient fakeOctopusClient() {
            return new OctopusCompletionClient(OCTOPUS, Clock.systemUTC());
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

    @BeforeAll
    void setUp() throws Exception {
        byte[] content;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("prompts/n1-test/v1.md")) {
            content = in.readAllBytes();
        }
        jdbc.sql("""
                        INSERT IGNORE INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at)
                        VALUES (1, 'n1-test', 1, ?, 'N1 integration test', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                .param(HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(content)))
                .update();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'agent.ai'")
                .update();
        flags.invalidate();
        sysConfig.invalidate();
    }

    @BeforeEach
    void reset() {
        OCTOPUS.complete = c -> R.success(response("claude-sonnet-5-5", "{\"label\":\"refund\"}"));
    }

    static AiCallCommand call(BizContext biz) {
        return new AiCallCommand(
                biz,
                "cs",
                "ticket-triage",
                "n1-test",
                1,
                Map.of("orderNo", "202611180001", "status", "SHIPPED", "state", "CA", "note", "Where is my desk?"),
                Optional.of(SCHEMA),
                "STANDARD");
    }

    Map<String, Object> lastCall() {
        return jdbc.sql("SELECT * FROM agt_ai_call ORDER BY created_at DESC, id DESC LIMIT 1")
                .query()
                .singleRow();
    }

    @Test
    @Order(1)
    void b2bCallGoesThroughOctopusAndIsAuditedAndPriced() {
        int before = OCTOPUS.calls.size();
        AiCallResult r = ai.complete(call(B2B));
        assertThat(r.outcome()).isEqualTo(AiOutcome.OK);
        assertThat(r.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(r.text()).isEqualTo("{\"label\":\"refund\"}");
        assertThat(OCTOPUS.calls).hasSize(before + 1);

        CompletionCall sent = OCTOPUS.calls.getLast();
        assertThat(sent.getCaller().getAppName()).isEqualTo("shopping-test");
        assertThat(CompletionSignatures.verify(SECRET, sent.getCaller())).isTrue();
        assertThat(sent.getModelTier()).isEqualTo("STANDARD");
        assertThat(sent.isCacheSystemPrompt()).isTrue();
        assertThat(sent.getSystemPrompt()).contains("order desk assistant");
        assertThat(sent.getMessages())
                .singleElement()
                .satisfies(m -> assertThat(m.getText()).contains("Where is my desk?"));
        assertThat(sent.getOutputJsonSchema()).isEqualTo(SCHEMA);
        assertThat(sent.getBizCode()).isEqualTo("self.voyageseek.2b");
        assertThat(sent.getRole()).isEqualTo("cs");
        assertThat(sent.getPromptRef()).isEqualTo("n1-test@1");

        Map<String, Object> row = lastCall();
        assertThat(row.get("id")).isEqualTo(r.callId());
        assertThat(row.get("provider_code")).isEqualTo("octopus");
        assertThat(row.get("model")).isEqualTo("claude-sonnet-5-5");
        assertThat(row.get("outcome")).isEqualTo("OK");
        assertThat(row.get("input_tokens")).isEqualTo(1000L);
        // 按实际模型的 sys_config 单价计价（与接入包同一套），花费为正
        assertThat((BigDecimal) row.get("cost_usd")).isPositive().isEqualByComparingTo(r.costUsd());
        assertThat(row.values()).noneMatch(v -> v instanceof String s && s.contains("Where is my desk"));
    }

    @Test
    @Order(2)
    void octopusErrorIsAuditedAsFailedAndReportedUnavailable() {
        OCTOPUS.complete = c -> R.fail(CompletionErrors.QUOTA_EXHAUSTED, "daily request limit reached: shopping-test");
        BizException e = catchThrowableOfType(BizException.class, () -> ai.complete(call(B2B)));
        assertThat(e.code()).isEqualTo("AGT_AI_UNAVAILABLE");
        Map<String, Object> row = lastCall();
        assertThat(row.get("provider_code")).isEqualTo("");
        assertThat(row.get("outcome")).isEqualTo("FAILED");
        assertThat(row.get("error_kind")).isEqualTo("QUOTA_EXHAUSTED");
    }

    @Test
    @Order(3)
    void retailStaysOnTheClaudePackage() {
        int before = OCTOPUS.calls.size();
        int stubBefore = STUB.messageRequests().size();
        AiCallResult r = ai.complete(call(RETAIL));
        assertThat(OCTOPUS.calls).hasSize(before);
        assertThat(STUB.messageRequests()).hasSize(stubBefore + 1);
        assertThat(lastCall().get("provider_code")).isEqualTo("claude");
        assertThat(r.outcome()).isNotNull();
    }

    @Test
    @Order(4)
    void batchGoesThroughOctopusAndResultsMapByCustomId() {
        long batchId = ai.submitBatch(new AiBatchCommand(
                B2B,
                "cs",
                "ticket-triage",
                "ao1-test",
                "n1-test",
                1,
                Optional.of(SCHEMA),
                "LIGHT",
                256,
                null,
                List.of(
                        new AiBatchCommand.Item(
                                "first", Map.of("orderNo", "1", "status", "S", "state", "CA", "note", "a")),
                        new AiBatchCommand.Item(
                                "second", Map.of("orderNo", "2", "status", "S", "state", "NY", "note", "b")))));
        Map<String, Object> batch = jdbc.sql("SELECT * FROM agt_ai_batch WHERE id = ?")
                .param(batchId)
                .query()
                .singleRow();
        assertThat(batch.get("provider_code")).isEqualTo("octopus");
        assertThat(batch.get("connection_id")).isEqualTo("octopus-main");
        assertThat(batch.get("provider_batch_id")).isEqualTo("octo_batch_1");
        assertThat(OCTOPUS.batches.getLast().getItems())
                .extracting(i -> i.getCustomId())
                .containsExactly("first", "second");

        jdbc.sql("UPDATE agt_ai_batch SET next_poll_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE id = ?")
                .param(batchId)
                .update();
        AgentTestAccess.pollDueBatches(ai);
        assertThat(jdbc.sql("SELECT status FROM agt_ai_batch WHERE id = ?")
                        .param(batchId)
                        .query(String.class)
                        .single())
                .isEqualTo("ENDED");
        List<AiBatchItemResult> results = ai.batchResults(batchId);
        assertThat(results).extracting(AiBatchItemResult::customId).containsExactlyInAnyOrder("first", "second");
        assertThat(results).allSatisfy(x -> assertThat(x.outcome()).isEqualTo(AiOutcome.OK));
    }
}
