package com.yuanyuan.plugin.aiclaude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaTextBlock;
import com.anthropic.models.beta.messages.BetaTextBlockParam;
import com.anthropic.models.beta.messages.BetaWebFetchTool20250910;
import com.anthropic.models.beta.messages.BetaWebFetchTool20260209;
import com.anthropic.models.beta.messages.BetaWebSearchTool20250305;
import com.anthropic.models.beta.messages.BetaWebSearchTool20260209;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.batches.BatchCreateParams;
import com.anthropic.models.beta.messages.batches.BetaMessageBatch;
import com.anthropic.models.beta.messages.batches.BetaMessageBatchIndividualResponse;
import com.anthropic.models.beta.messages.batches.BetaMessageBatchResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.AiCapability;
import com.yuanyuan.spi.ai.AiModelProvider;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchPort;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.Citation;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.Message;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.ai.ServerTool;
import com.yuanyuan.spi.ai.ServerToolUsage;
import com.yuanyuan.spi.ai.Usage;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Claude API 接入包（平台 SPI 计划 N1，platform-spi #502）：用官方 Java SDK（{@code com.anthropic:anthropic-java}，包的私有依赖）调用
 * Messages API 与 Message Batches API。
 *
 * <ul>
 *   <li>客户端：{@code AnthropicOkHttpClient.builder()} 显式给 API key（凭证 {@code apiKey}）与 base-url（连接参数 {@code base-url}，缺省
 *       {@code https://api.anthropic.com}；dev 指向 claude-mock），不读进程环境变量；{@code maxRetries = 0}（重试由平台按错误分类决定），
 *       超时取连接参数 {@code timeout-ms}（缺省 240 秒，小于契约的 {@code AiTimeouts.COMPLETE_MS}）。按「key 摘要 + base-url + 超时」缓存。
 *   <li>模型：请求带模型名就用它；否则按档位取连接参数 {@code model.standard}（缺省 {@code claude-opus-5-5}）/ {@code model.light}（缺省
 *       {@code claude-haiku-5-5}）。不发 {@code thinking}（Opus 5.5 只接受自适应，缺省即是）与 {@code temperature}。
 *   <li>请求一律走 beta 端点：结构化输出 {@code output_config.format}（JSON Schema）、推理力度 {@code output_config.effort}、系统提示块上的
 *       {@code cache_control}；服务端拒答回落（beta {@code server-side-fallback-2026-07-01}，{@code fallbacks: "default"}）对非 Haiku 模型
 *       默认开启（Haiku 没有服务端回落），连接参数 {@code fallbacks=false} 可关。回落后实际作答的模型取响应里的 {@code model}。
 *   <li>服务端工具（契约 1.1，平台 SPI 计划 X1-1）：网页搜索 / 抓取映射到官方工具，Opus、Sonnet 用带动态过滤的 {@code web_search_20260209} /
 *       {@code web_fetch_20260209}，其他模型（Haiku）用基础版 {@code web_search_20250305} / {@code web_fetch_20250910}；结果里文本块的
 *       {@code web_search_result_location} 引用转成 {@link Citation}，{@code usage.server_tool_use} 转成 {@link ServerToolUsage}。
 *   <li>拒答（{@code stop_reason = refusal}）作为结果返回。错误分类见 {@link #classify}。日志与异常消息只有状态码、错误类型与请求 id，不含提示词与输出。
 * </ul>
 */
public class ClaudeAiModelProvider implements AiModelProvider {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAiModelProvider.class);

    /** 提供方 code（业务身份绑定 {@code capabilities.ai.providers: [claude]}）。 */
    public static final String CODE = "claude";

    static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    static final String DEFAULT_STANDARD_MODEL = "claude-opus-5-5";
    static final String DEFAULT_LIGHT_MODEL = "claude-haiku-5-5";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(240);

    static final Set<String> CAPABILITIES =
            Stream.of(AiCapability.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());

    private final Clock clock;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, AnthropicClient> clients = new ConcurrentHashMap<>();
    private final Batches batches = new Batches();

    /** ServiceLoader 用的无参构造。 */
    public ClaudeAiModelProvider() {
        this(Clock.systemUTC());
    }

    ClaudeAiModelProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Claude API", "1.1", CAPABILITIES);
    }

    /** 只看本连接的 API key 是否配置（不访问 Claude API）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return apiKey(ctx).isPresent()
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("apiKey missing", clock.instant());
    }

    @Override
    public CompletionResult complete(CallContext ctx, CompletionRequest request) {
        String model = model(ctx, request);
        MessageCreateParams.Builder b =
                MessageCreateParams.builder().model(model).maxTokens(request.maxOutputTokens());
        system(request).ifPresent(b::systemOfBetaTextBlockParams);
        outputConfig(request).ifPresent(b::outputConfig);
        for (ServerTool t : request.serverTools()) {
            addTool(b, t, model);
        }
        for (Message m : request.messages()) {
            if (m.role() == Message.Role.USER) {
                b.addUserMessage(m.text());
            } else {
                b.addAssistantMessage(m.text());
            }
        }
        if (fallbacks(ctx, model)) {
            b.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacksDefault();
        }
        BetaMessage response;
        try {
            response = client(ctx).beta().messages().create(b.build());
        } catch (AnthropicException e) {
            throw classify("messages", e);
        }
        return result(response);
    }

    @Override
    public Optional<BatchPort> batches() {
        return Optional.of(batches);
    }

    // ---------------------------------------------------------------- 批量

    private final class Batches implements BatchPort {

        /** 批量请求不带服务端回落（回落只对同步 Messages 请求开放）；拒答的条目作为成功结果返回、{@code refused()} 为真。 */
        @Override
        public String submit(CallContext ctx, List<BatchItem> items) {
            if (items == null || items.isEmpty()) {
                throw SpiException.invalidRequest("a batch needs at least one item");
            }
            BatchCreateParams.Builder batch = BatchCreateParams.builder();
            for (BatchItem item : items) {
                CompletionRequest request = item.request();
                String batchModel = model(ctx, request);
                BatchCreateParams.Request.Params.Builder p = BatchCreateParams.Request.Params.builder()
                        .model(batchModel)
                        .maxTokens(request.maxOutputTokens());
                system(request).ifPresent(p::systemOfBetaTextBlockParams);
                outputConfig(request).ifPresent(p::outputConfig);
                for (ServerTool t : request.serverTools()) {
                    addBatchTool(p, t, batchModel);
                }
                for (Message m : request.messages()) {
                    if (m.role() == Message.Role.USER) {
                        p.addUserMessage(m.text());
                    } else {
                        p.addAssistantMessage(m.text());
                    }
                }
                batch.addRequest(BatchCreateParams.Request.builder()
                        .customId(item.customId())
                        .params(p.build())
                        .build());
            }
            try {
                return client(ctx)
                        .beta()
                        .messages()
                        .batches()
                        .create(batch.build())
                        .id();
            } catch (AnthropicException e) {
                throw classify("batches/create", e);
            }
        }

        @Override
        public BatchStatus poll(CallContext ctx, String batchId) {
            BetaMessageBatch b;
            try {
                b = client(ctx).beta().messages().batches().retrieve(batchId);
            } catch (AnthropicException e) {
                throw classify("batches/retrieve", e);
            }
            BatchStatus.State state = switch (b.processingStatus().asString()) {
                case "ended" -> BatchStatus.State.ENDED;
                case "canceling" -> BatchStatus.State.CANCELING;
                default -> BatchStatus.State.IN_PROGRESS;
            };
            var c = b.requestCounts();
            return new BatchStatus(
                    b.id(), state, c.processing(), c.succeeded(), c.errored(), c.canceled(), c.expired());
        }

        @Override
        public List<BatchItemResult> results(CallContext ctx, String batchId) {
            List<BatchItemResult> out = new ArrayList<>();
            try (StreamResponse<BetaMessageBatchIndividualResponse> stream =
                    client(ctx).beta().messages().batches().resultsStreaming(batchId)) {
                stream.stream().forEach(r -> out.add(itemResult(r)));
            } catch (AnthropicException e) {
                throw classify("batches/results", e);
            }
            return out;
        }

        private BatchItemResult itemResult(BetaMessageBatchIndividualResponse r) {
            BetaMessageBatchResult res = r.result();
            if (res.succeeded().isPresent()) {
                return new BatchItemResult(
                        r.customId(),
                        BatchItemResult.Outcome.SUCCEEDED,
                        Optional.of(result(res.succeeded().get().message())),
                        "");
            }
            if (res.errored().isPresent()) {
                String type = res.errored().get().error().error().type().asString();
                return new BatchItemResult(r.customId(), BatchItemResult.Outcome.ERRORED, Optional.empty(), type);
            }
            return new BatchItemResult(
                    r.customId(),
                    res.isExpired() ? BatchItemResult.Outcome.EXPIRED : BatchItemResult.Outcome.CANCELED,
                    Optional.empty(),
                    "");
        }
    }

    // ---------------------------------------------------------------- 请求与结果

    static String model(CallContext ctx, CompletionRequest request) {
        return request.model()
                .orElseGet(() -> request.modelTier() == ModelTier.LIGHT
                        ? ctx.setting("model.light").filter(s -> !s.isBlank()).orElse(DEFAULT_LIGHT_MODEL)
                        : ctx.setting("model.standard")
                                .filter(s -> !s.isBlank())
                                .orElse(DEFAULT_STANDARD_MODEL));
    }

    /** 服务端拒答回落：缺省开启，Haiku 没有回落不发（发了会被拒）。 */
    static boolean fallbacks(CallContext ctx, String model) {
        boolean enabled = ctx.setting("fallbacks")
                .map(String::trim)
                .map(Boolean::parseBoolean)
                .orElse(true);
        return enabled && !model.startsWith("claude-haiku");
    }

    /** 带动态过滤的工具版本只给 Opus / Sonnet 4.6 及以后（含 Fable、Mythos）；Haiku 与未知模型用基础版。 */
    static boolean dynamicFilteringTools(String model) {
        return !model.startsWith("claude-haiku");
    }

    private static void addTool(MessageCreateParams.Builder b, ServerTool t, String model) {
        boolean dynamic = dynamicFilteringTools(model);
        switch (t.type()) {
            case WEB_SEARCH -> {
                if (dynamic) {
                    BetaWebSearchTool20260209.Builder w =
                            BetaWebSearchTool20260209.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                } else {
                    BetaWebSearchTool20250305.Builder w =
                            BetaWebSearchTool20250305.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                }
            }
            case WEB_FETCH -> {
                if (dynamic) {
                    BetaWebFetchTool20260209.Builder w =
                            BetaWebFetchTool20260209.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                } else {
                    BetaWebFetchTool20250910.Builder w =
                            BetaWebFetchTool20250910.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                }
            }
        }
    }

    private static void addBatchTool(BatchCreateParams.Request.Params.Builder b, ServerTool t, String model) {
        boolean dynamic = dynamicFilteringTools(model);
        switch (t.type()) {
            case WEB_SEARCH -> {
                if (dynamic) {
                    BetaWebSearchTool20260209.Builder w =
                            BetaWebSearchTool20260209.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                } else {
                    BetaWebSearchTool20250305.Builder w =
                            BetaWebSearchTool20250305.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                }
            }
            case WEB_FETCH -> {
                if (dynamic) {
                    BetaWebFetchTool20260209.Builder w =
                            BetaWebFetchTool20260209.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                } else {
                    BetaWebFetchTool20250910.Builder w =
                            BetaWebFetchTool20250910.builder().maxUses(t.maxUses());
                    if (!t.allowedDomains().isEmpty()) {
                        w.allowedDomains(t.allowedDomains());
                    }
                    b.addTool(w.build());
                }
            }
        }
    }

    private static Optional<List<BetaTextBlockParam>> system(CompletionRequest request) {
        if (request.systemPrompt().isEmpty()) {
            return Optional.empty();
        }
        BetaTextBlockParam.Builder block = BetaTextBlockParam.builder().text(request.systemPrompt());
        if (request.cacheSystemPrompt()) {
            block.cacheControl(BetaCacheControlEphemeral.builder().build());
        }
        return Optional.of(List.of(block.build()));
    }

    private Optional<BetaOutputConfig> outputConfig(CompletionRequest request) {
        if (request.effort() == null && request.outputJsonSchema().isEmpty()) {
            return Optional.empty();
        }
        BetaOutputConfig.Builder c = BetaOutputConfig.builder();
        if (request.effort() != null) {
            c.effort(BetaOutputConfig.Effort.of(request.effort()));
        }
        request.outputJsonSchema()
                .ifPresent(schema -> c.format(
                        BetaJsonOutputFormat.builder().schema(schema(schema)).build()));
        return Optional.of(c.build());
    }

    private BetaJsonOutputFormat.Schema schema(String schemaJson) {
        Map<String, Object> parsed;
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = json.readValue(schemaJson, Map.class);
            parsed = m;
        } catch (JsonProcessingException | ClassCastException e) {
            throw SpiException.invalidRequest("outputJsonSchema is not a JSON object");
        }
        BetaJsonOutputFormat.Schema.Builder s = BetaJsonOutputFormat.Schema.builder();
        parsed.forEach((k, v) -> s.putAdditionalProperty(k, JsonValue.from(v)));
        return s.build();
    }

    private static CompletionResult result(BetaMessage m) {
        String text = m.content().stream()
                .map(BetaContentBlock::text)
                .flatMap(Optional::stream)
                .map(t -> t.text())
                .collect(Collectors.joining());
        var u = m.usage();
        Usage usage = new Usage(
                u.inputTokens(),
                u.outputTokens(),
                u.cacheReadInputTokens().orElse(0L),
                u.cacheCreationInputTokens().orElse(0L));
        String stop = m.stopReason().map(r -> r.asString()).orElse("");
        List<Citation> citations = new ArrayList<>();
        m.content().stream()
                .map(BetaContentBlock::text)
                .flatMap(Optional::stream)
                .map(BetaTextBlock::citations)
                .flatMap(Optional::stream)
                .flatMap(List::stream)
                .forEach(c -> c.webSearchResultLocation()
                        .ifPresent(w ->
                                citations.add(new Citation(w.url(), w.title().orElse(""), w.citedText()))));
        ServerToolUsage tools = u.serverToolUse()
                .map(s -> new ServerToolUsage(s.webSearchRequests(), s.webFetchRequests()))
                .orElse(ServerToolUsage.NONE);
        return new CompletionResult(m.model().asString(), text, usage, stop, citations, tools);
    }

    // ---------------------------------------------------------------- 客户端与错误

    private AnthropicClient client(CallContext ctx) {
        String key = apiKey(ctx)
                .orElseThrow(() -> SpiException.authFailed(
                        "apiKey missing for connection " + ctx.connection().connectionId()));
        String baseUrl = ctx.setting("base-url").filter(s -> !s.isBlank()).orElse(DEFAULT_BASE_URL);
        Duration timeout = ctx.setting("timeout-ms")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> Duration.ofMillis(Long.parseLong(s)))
                .orElse(DEFAULT_TIMEOUT);
        String cacheKey = sha256(key) + "|" + baseUrl + "|" + timeout.toMillis();
        return clients.computeIfAbsent(
                cacheKey,
                k -> AnthropicOkHttpClient.builder()
                        .apiKey(key)
                        .baseUrl(baseUrl)
                        .maxRetries(0)
                        .timeout(timeout)
                        .build());
    }

    private static Optional<String> apiKey(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(s -> !s.isBlank());
    }

    /**
     * SDK 异常 → 契约错误分类：429 → RATE_LIMITED（带 retry-after）；401 / 403 → AUTH_FAILED；402（余额不足）→ QUOTA_EXHAUSTED；
     * 408 / 409 / 5xx / 529（过载）→ RETRYABLE；其余 4xx → INVALID_REQUEST；读超时 → UNKNOWN_OUTCOME（请求可能已被处理、已计费）；
     * 其余 IO（连接失败、连接被断开）→ RETRYABLE；响应结构无法解析等 → UNKNOWN_OUTCOME。
     */
    static SpiException classify(String operation, AnthropicException e) {
        if (e instanceof AnthropicServiceException s) {
            int status = s.statusCode();
            String type = s.errorType().map(Object::toString).orElse("");
            String request =
                    s.headers().values("request-id").stream().findFirst().orElse("");
            String msg =
                    "claude " + operation + " failed: status=" + status + " type=" + type + " request-id=" + request;
            log.info(msg);
            return switch (status) {
                case 429 -> SpiException.rateLimited(msg, retryAfter(s));
                case 401, 403 -> SpiException.authFailed(msg);
                case 402 -> SpiException.quotaExhausted(msg);
                case 408, 409 -> SpiException.retryable(msg);
                default -> status >= 500 ? SpiException.retryable(msg) : SpiException.invalidRequest(msg);
            };
        }
        if (e instanceof AnthropicIoException) {
            if (timedOut(e)) {
                return SpiException.unknownOutcome("claude " + operation + " timed out", e);
            }
            return SpiException.retryable("claude " + operation + " io failure: " + rootType(e), e);
        }
        return SpiException.unknownOutcome(
                "claude " + operation + " failed: " + e.getClass().getSimpleName(), e);
    }

    private static boolean timedOut(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException) {
                return true;
            }
            if (t instanceof InterruptedIOException && "timeout".equals(t.getMessage())) {
                return true;
            }
        }
        return false;
    }

    private static String rootType(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName();
    }

    private static Duration retryAfter(AnthropicServiceException e) {
        return e.headers().values("retry-after").stream()
                .findFirst()
                .map(String::trim)
                .flatMap(v -> {
                    try {
                        return Optional.of(Duration.ofSeconds(Long.parseLong(v)));
                    } catch (NumberFormatException ex) {
                        return Optional.empty();
                    }
                })
                .orElse(null);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
