package com.yuanyuan.spi.tck.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.AiCapability;
import com.yuanyuan.spi.ai.AiModelProvider;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchPort;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * AI 模型契约的 TCK（平台 SPI 计划 N1 步骤 1，platform-spi #501）。包的 {@code <Code>AiModelProviderTckTest} 继承本类，交出一个按场景应答的
 * 「模型服务」（录制服务器 {@link TaxStubServer}，与税务 TCK 共用）：
 *
 * <ul>
 *   <li>能力与端口一致（{@link #SPEC}，基类检查）：BATCH ↔ 批量端口；STRUCTURED_OUTPUT、PROMPT_CACHE 不对应端口
 *   <li>补全返回实际模型、正文与用量；结构化输出的请求带上 JSON Schema；系统提示按请求加缓存标记（不要求时不加）
 *   <li>拒答作为结果返回，不抛异常
 *   <li>错误分类：429 → RATE_LIMITED（带 retry-after）；500 / 过载 → RETRYABLE；401 → AUTH_FAILED；400 → INVALID_REQUEST；
 *       网络错误 → RETRYABLE；读超时 → UNKNOWN_OUTCOME；异常消息不含提示词
 *   <li>批量结果乱序时按 customId 对应
 *   <li>凭证不齐时 health 为 DOWN，齐全时 UP，且 health 不访问外部服务
 *   <li>契约 1.1（X1-1）：声明 SERVER_TOOLS 的提供方把网页搜索工具与次数上限发出去，结果带引用与搜索次数（场景 {@link Scenario#WEB_SEARCH}）
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class AiModelProviderTck extends PackageTck {

    /** AI 契约的能力 → 端口。 */
    public static final ContractSpec<AiModelProvider> SPEC = ContractSpec.of(AiModelProvider.class)
            .port("batches", AiModelProvider::batches, AiCapability.BATCH.name())
            .capability(
                    AiCapability.STRUCTURED_OUTPUT.name(),
                    AiCapability.PROMPT_CACHE.name(),
                    AiCapability.SERVER_TOOLS.name())
            .build();

    /** TCK 的提示词里带的标记：异常消息、toString 里不得出现。 */
    public static final String PROMPT_MARKER = "tck-prompt-marker";

    /** TCK 的结构化输出 schema 里带的字段名：发出的请求里必须出现。 */
    public static final String SCHEMA_MARKER = "tck_schema_marker_field";

    /** 结构化输出用的 schema（JSON Schema，对象，两个字段）。 */
    public static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"" + SCHEMA_MARKER
            + "\":{\"type\":\"string\"},\"score\":{\"type\":\"integer\"}},\"required\":[\"" + SCHEMA_MARKER
            + "\",\"score\"],\"additionalProperties\":false}";

    /** 「模型服务」要模拟的场景。 */
    public enum Scenario {
        /**
         * 正常应答：补全返回非空正文与用量；批量接口可用：提交后第一次查询为处理中、之后为已结束，结果<b>按提交的倒序</b>返回，每条成功结果的正文为
         * {@code result-<customId>}。
         */
        OK,
        /** 补全被模型拒答（Claude：HTTP 200、stop_reason = refusal）。 */
        REFUSAL,
        /** 401。 */
        AUTH_FAILED,
        /** 429，带 retry-after 头（秒）。 */
        RATE_LIMITED,
        /** 500。 */
        SERVER_ERROR,
        /** 服务过载（Claude：529）。 */
        OVERLOADED,
        /** 400（请求非法）。 */
        BAD_REQUEST,
        /**
         * 带服务端网页搜索的补全（契约 1.1）：应答含一次搜索、正文带至少一条引用（链接 {@link #WEB_SEARCH_URL}），服务端工具用量里搜索次数为 1。
         */
        WEB_SEARCH
    }

    /** WEB_SEARCH 场景里引用的链接。 */
    public static final String WEB_SEARCH_URL = "https://news.example.com/gift-guide-2026";

    private TaxStubServer server;

    // ---------------------------------------------------------------- 包测试实现

    /** 指向录制服务器的连接参数（base-url 等）；{@code timeout} 为包内单次请求的超时。 */
    protected abstract Map<String, String> settings(String baseUrl, Duration timeout);

    /** 齐全的凭证（测试值）。 */
    protected abstract Map<String, String> credentials();

    /** 按场景应答一个请求（含批量的提交、查询与取结果）。 */
    protected abstract Response respond(Request request, Scenario scenario);

    /** 这个补全请求的系统提示是否带了缓存标记（Claude：system 块上的 cache_control）。 */
    protected abstract boolean systemPromptCacheMarked(Request request);

    // ---------------------------------------------------------------- 基类

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    protected final AiModelProvider provider() {
        List<AiModelProvider> found = packageUnderTest().providers().stream()
                .filter(AiModelProvider.class::isInstance)
                .map(AiModelProvider.class::cast)
                .toList();
        assertThat(found).as("AI model providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    protected final TaxStubServer server() {
        if (server == null) {
            server = new TaxStubServer();
        }
        return server;
    }

    protected final CallContext ctx() {
        return ctx(credentials(), Duration.ofSeconds(5));
    }

    protected final CallContext ctx(Map<String, String> credentials, Duration timeout) {
        return callContext(credentials, settings(server().baseUrl(), timeout));
    }

    protected final void scenario(Scenario s) {
        server().clear();
        server().respondWith(r -> respond(r, s));
    }

    /** 带系统提示（要求缓存）与 TCK 标记的普通请求。 */
    public static CompletionRequest plainRequest(boolean cache) {
        return CompletionRequest.of(
                ModelTier.STANDARD,
                null,
                "You are a careful shop assistant. " + PROMPT_MARKER,
                cache,
                "Summarize order 1001. " + PROMPT_MARKER,
                null,
                512,
                "low");
    }

    /** 结构化输出请求（轻任务档）。 */
    public static CompletionRequest structuredRequest() {
        return CompletionRequest.of(
                ModelTier.LIGHT,
                null,
                "Classify the ticket.",
                false,
                "Ticket 77: where is my parcel?",
                SCHEMA,
                256,
                null);
    }

    @BeforeEach
    void resetServer() {
        scenario(Scenario.OK);
    }

    @AfterAll
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    public void descriptorIsAiModelProvider() {
        AiModelProvider p = provider();
        assertThat(p.descriptor().code()).isNotBlank();
        assertThat(p.descriptor().contractMajor()).isEqualTo(1);
    }

    @Test
    public void completionReturnsTheModelTextAndUsage() {
        CompletionResult r = provider().complete(ctx(), plainRequest(false));
        assertThat(r.model()).isNotBlank();
        assertThat(r.text()).isNotBlank();
        assertThat(r.refused()).isFalse();
        assertThat(r.usage().inputTokens()
                        + r.usage().cacheReadTokens()
                        + r.usage().cacheWriteTokens())
                .isPositive();
        assertThat(r.usage().outputTokens()).isPositive();
        assertThat(server().requests()).hasSize(1);
        assertThat(r.toString()).doesNotContain(PROMPT_MARKER);
    }

    @Test
    public void structuredOutputRequestCarriesTheSchema() {
        if (!provider().descriptor().declares(AiCapability.STRUCTURED_OUTPUT.name())) {
            return;
        }
        provider().complete(ctx(), structuredRequest());
        assertThat(server().requests()).hasSize(1);
        assertThat(server().requests().getFirst().body())
                .as("the JSON schema is sent with the request")
                .contains(SCHEMA_MARKER);
    }

    @Test
    public void serverToolsAreSentAndCitationsAndSearchCountReturned() {
        if (!provider().descriptor().declares(AiCapability.SERVER_TOOLS.name())) {
            return;
        }
        scenario(Scenario.WEB_SEARCH);
        CompletionResult r = provider()
                .complete(
                        ctx(),
                        plainRequest(false).withServerTools(List.of(com.yuanyuan.spi.ai.ServerTool.webSearch(3))));
        assertThat(server().requests()).hasSize(1);
        assertThat(server().requests().getFirst().body())
                .as("the web search tool and its max_uses are sent")
                .contains("web_search")
                .contains("\"max_uses\":3");
        assertThat(r.citations()).as("citations").isNotEmpty();
        assertThat(r.citations()).anyMatch(c -> c.url().equals(WEB_SEARCH_URL));
        assertThat(r.serverToolUsage().webSearchRequests()).isEqualTo(1);
        assertThat(r.toString()).doesNotContain(PROMPT_MARKER);
    }

    @Test
    public void requestsWithoutServerToolsCarryNoTools() {
        provider().complete(ctx(), plainRequest(false));
        assertThat(server().requests().getFirst().body()).doesNotContain("web_search");
    }

    @Test
    public void systemPromptIsMarkedForCachingOnlyWhenAsked() {
        if (!provider().descriptor().declares(AiCapability.PROMPT_CACHE.name())) {
            return;
        }
        provider().complete(ctx(), plainRequest(true));
        provider().complete(ctx(), plainRequest(false));
        List<Request> sent = server().requests();
        assertThat(sent).hasSize(2);
        assertThat(systemPromptCacheMarked(sent.get(0))).as("cache requested").isTrue();
        assertThat(systemPromptCacheMarked(sent.get(1)))
                .as("cache not requested")
                .isFalse();
    }

    @Test
    public void refusalIsReturnedAsAResult() {
        scenario(Scenario.REFUSAL);
        CompletionResult r = provider().complete(ctx(), plainRequest(false));
        assertThat(r.refused()).isTrue();
    }

    @Test
    public void errorsAreClassified() {
        SpiException limited = errorIn(Scenario.RATE_LIMITED);
        assertThat(limited.kind()).isEqualTo(SpiException.Kind.RATE_LIMITED);
        assertThat(limited.retryAfter()).as("retry-after is passed on").isPresent();
        assertThat(errorIn(Scenario.SERVER_ERROR).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(errorIn(Scenario.OVERLOADED).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(errorIn(Scenario.AUTH_FAILED).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(errorIn(Scenario.BAD_REQUEST).kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);

        server().clear();
        server().respondWith(r -> Response.drop());
        assertThat(completeError(ctx()).kind()).as("network error").isEqualTo(SpiException.Kind.RETRYABLE);

        server().clear();
        server().respondWith(r -> respond(r, Scenario.OK).delayed(Duration.ofMillis(1500)));
        assertThat(completeError(ctx(credentials(), Duration.ofMillis(300))).kind())
                .as("read timeout")
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    public void errorMessagesDoNotCarryThePrompt() {
        for (Scenario s : List.of(Scenario.BAD_REQUEST, Scenario.SERVER_ERROR, Scenario.AUTH_FAILED)) {
            SpiException e = errorIn(s);
            assertThat(String.valueOf(e.getMessage())).as(s.name()).doesNotContain(PROMPT_MARKER);
        }
    }

    @Test
    public void batchResultsAreMatchedByCustomIdNotByOrder() {
        AiModelProvider p = provider();
        Optional<BatchPort> port = p.batches();
        if (!p.descriptor().declares(AiCapability.BATCH.name())) {
            assertThat(port).isEmpty();
            return;
        }
        BatchPort batches = port.orElseThrow();
        List<BatchItem> items = Stream.of("item-a", "item-b", "item-c")
                .map(id -> new BatchItem(id, structuredRequest()))
                .toList();
        String batchId = batches.submit(ctx(), items);
        assertThat(batchId).isNotBlank();
        BatchStatus status = batches.poll(ctx(), batchId);
        for (int i = 0; i < 5 && !status.ended(); i++) {
            status = batches.poll(ctx(), batchId);
        }
        assertThat(status.ended()).as("stub batch ends after polling").isTrue();
        assertThat(status.batchId()).isEqualTo(batchId);
        List<BatchItemResult> results = batches.results(ctx(), batchId);
        assertThat(results)
                .extracting(BatchItemResult::customId)
                .containsExactlyInAnyOrder("item-a", "item-b", "item-c");
        assertThat(results.getFirst().customId())
                .as("stub returns results in reverse order")
                .isEqualTo("item-c");
        Map<String, BatchItemResult> byId =
                results.stream().collect(Collectors.toMap(BatchItemResult::customId, Function.identity()));
        byId.forEach((id, r) -> {
            assertThat(r.outcome()).isEqualTo(BatchItemResult.Outcome.SUCCEEDED);
            CompletionResult c = r.result().orElseThrow();
            assertThat(c.text()).isEqualTo("result-" + id);
            assertThat(c.usage().outputTokens()).isPositive();
        });
    }

    @Test
    public void healthFollowsCredentialsWithoutCallingTheService() {
        AiModelProvider p = provider();
        assertThat(p.health(ctx()).state()).isEqualTo(HealthStatus.State.UP);
        assertThat(p.health(ctx(Map.of(), Duration.ofSeconds(2))).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(server().requests()).isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    private SpiException errorIn(Scenario s) {
        scenario(s);
        return completeError(ctx());
    }

    private SpiException completeError(CallContext ctx) {
        SpiException e =
                catchThrowableOfType(SpiException.class, () -> provider().complete(ctx, plainRequest(false)));
        assertThat(e).as("complete should throw SpiException").isNotNull();
        return e;
    }

    /** 连接 {@code tck}（沙箱）、给定凭证与参数。 */
    public static CallContext callContext(Map<String, String> credentials, Map<String, String> settings) {
        Clock clock = Clock.systemUTC();
        Map<String, String> creds = Map.copyOf(credentials);
        return new CallContext(
                BizContext.of("vsmall.2c"),
                new ConnectionRef("tck", "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(creds.get(name)).filter(v -> !v.isBlank()),
                new TckCallContexts.MapTokenCache(),
                CallBudget.unlimited(),
                settings,
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }
}
