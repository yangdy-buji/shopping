package com.yuanyuan.selection.application.sources;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCitation;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiServerTool;
import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.application.SelectionSettings;
import com.yuanyuan.selection.domain.DedupKeys;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.DiscoverPort;
import com.yuanyuan.spi.trend.DiscoverQuery;
import com.yuanyuan.spi.trend.Evidence;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.Page;
import com.yuanyuan.spi.trend.ProductHint;
import com.yuanyuan.spi.trend.QuotaModel;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TextGuards;
import com.yuanyuan.spi.trend.TrendReasons;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import com.yuanyuan.spi.trend.VerifyPort;
import com.yuanyuan.spi.trend.VerifyQuery;
import com.yuanyuan.spi.trend.Window;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 网页搜索热度来源（平台默认提供方，code {@value #CODE}；平台 SPI 计划 X1 步骤 4，待定 X1-1 按推荐）：经 agent 的 {@link AiCompletionApi}（预算、审计、
 * 个人信息守卫都在网关）调 Claude 的服务端网页搜索，不做成接入包。
 *
 * <ul>
 *   <li>{@code discover}（去重键含检索式：不同检索式提到同一主题是两次观测）：sys_config {@code selection.websearch.queries} 的每个检索式一页（一次 AI 调用：角色 {@value #ROLE}、技能
 *       {@code trend.discover}、提示词 {@code trend-discover/v1}、档位 {@code selection.websearch.model-tier}、网页搜索最多
 *       {@code selection.websearch.max-searches} 次、结构化输出）→ KEYWORD / PRODUCT_MENTION、MENTIONS；
 *   <li>{@code verify}：一批关键词一次 AI 调用（提示词 {@code trend-verify/v1}）→ 每词一条 MENTIONS；
 *   <li>每次 AI 调用前 {@code budget().acquire("web_search", 次数上限)}；AI 网关的错误换成契约分类：超预算 → QUOTA_EXHAUSTED、AI 关闭 → UNSUPPORTED、
 *       不可用 → RETRYABLE、提示变量含个人信息 → INVALID_REQUEST；拒答 → INVALID_REQUEST、输出不合法 → RETRYABLE。
 *   <li>证据只留 https 链接，没有时用网关返回的引用；标题、摘录有个人信息形态即丢弃。合规 OFFICIAL_API（Claude 官方工具）。
 * </ul>
 */
@Component
public class WebSearchTrendSource implements TrendSourceProvider {

    public static final String CODE = "websearch";
    public static final String ROLE = "selector";
    static final String DISCOVER_PROMPT = "trend-discover";
    static final String VERIFY_PROMPT = "trend-verify";
    static final int MAX_ITEMS = 15;
    static final int MAX_VERIFY_KEYWORDS = 10;

    static final String DISCOVER_SCHEMA = """
            {"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{\
            "subject":{"type":"string"},"kind":{"type":"string","enum":["KEYWORD","PRODUCT_MENTION"]},\
            "category":{"type":"string"},"mentions":{"type":"integer"},"productTitle":{"type":"string"},\
            "evidence":{"type":"array","items":{"type":"object","properties":{"url":{"type":"string"},\
            "title":{"type":"string"},"publisher":{"type":"string"}},"required":["url","title","publisher"],\
            "additionalProperties":false}}},"required":["subject","kind","category","mentions","productTitle","evidence"],\
            "additionalProperties":false}}},"required":["items"],"additionalProperties":false}""";

    static final String VERIFY_SCHEMA = """
            {"type":"object","properties":{"results":{"type":"array","items":{"type":"object","properties":{\
            "keyword":{"type":"string"},"mentions":{"type":"integer"},"evidence":{"type":"array","items":{\
            "type":"object","properties":{"url":{"type":"string"},"title":{"type":"string"},\
            "publisher":{"type":"string"}},"required":["url","title","publisher"],"additionalProperties":false}}},\
            "required":["keyword","mentions","evidence"],"additionalProperties":false}}},"required":["results"],\
            "additionalProperties":false}""";

    static final TrendSourceProfile PROFILE = new TrendSourceProfile(
            EnumSet.of(SourceCapability.DISCOVER, SourceCapability.VERIFY, SourceCapability.PRODUCT_HINTS),
            Set.of(SignalKind.KEYWORD, SignalKind.PRODUCT_MENTION),
            Set.of(MetricType.MENTIONS),
            Set.of("US"),
            ComplianceClass.OFFICIAL_API,
            Duration.ofDays(1),
            new QuotaModel(3, 0, MAX_VERIFY_KEYWORDS, SelectionSettingsLimits.MAX_QUERIES),
            Duration.ofDays(90),
            true);

    private final AiCompletionApi ai;
    private final SelectionSettings settings;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Discover discover = new Discover();
    private final Verify verify = new Verify();

    public WebSearchTrendSource(AiCompletionApi ai, SelectionSettings settings) {
        this.ai = ai;
        this.settings = settings;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Web search (Claude)", "1.0", PROFILE.capabilityNames());
    }

    /** 不调用 AI（不花钱）：只看有没有检索式。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return settings.websearchQueries().isEmpty()
                ? HealthStatus.degraded("no queries configured", ctx.clock().instant())
                : HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public TrendSourceProfile profile() {
        return PROFILE;
    }

    @Override
    public Optional<DiscoverPort> discover() {
        return Optional.of(discover);
    }

    @Override
    public Optional<VerifyPort> verify() {
        return Optional.of(verify);
    }

    private final class Discover implements DiscoverPort {
        @Override
        public Page<TrendSignal> discover(CallContext ctx, DiscoverQuery q, Optional<String> cursor) {
            List<String> queries = settings.websearchQueries();
            int index = cursor.map(Integer::parseInt).orElse(0);
            if (index >= queries.size()) {
                return Page.last(List.of());
            }
            String query = queries.get(index);
            AiCallResult r = call(
                    ctx,
                    "trend.discover",
                    DISCOVER_PROMPT,
                    Map.of(
                            "query", query,
                            "region", q.region(),
                            "from", day(q.window().from().toString()),
                            "to", day(q.window().to().toString()),
                            "max_items", String.valueOf(MAX_ITEMS)),
                    DISCOVER_SCHEMA);
            List<TrendSignal> items = new ArrayList<>();
            Map<String, TrendSignal> seen = new LinkedHashMap<>();
            for (JsonNode item : read(r).path("items")) {
                String subject = item.path("subject").asString("").strip();
                if (subject.isEmpty()
                        || subject.length() > TrendSignal.MAX_SUBJECT
                        || TextGuards.looksLikePii(subject)) {
                    continue;
                }
                boolean product = "PRODUCT_MENTION".equals(item.path("kind").asString(""));
                String productTitle = TextGuards.dropIfPii(
                        item.path("productTitle").asString("").strip());
                String category = item.path("category").asString("").strip();
                List<Evidence> evidence = evidence(item.path("evidence"), r.citations());
                String key = DedupKeys.of(
                        "ws", DedupKeys.normalize(subject), DedupKeys.normalize(query), q.region(), window(q.window()));
                seen.putIfAbsent(
                        key,
                        new TrendSignal(
                                "",
                                key,
                                product ? SignalKind.PRODUCT_MENTION : SignalKind.KEYWORD,
                                subject,
                                product && !productTitle.isEmpty()
                                        ? Optional.of(ProductHint.titled(productTitle))
                                        : Optional.empty(),
                                category.isEmpty() ? Optional.empty() : Optional.of(category),
                                MetricType.MENTIONS,
                                Math.max(
                                        evidence.size(),
                                        Math.max(0, item.path("mentions").asLong(0))),
                                Optional.empty(),
                                evidence,
                                q.region(),
                                q.window().to(),
                                q.window()));
            }
            items.addAll(seen.values());
            int next = index + 1;
            return new Page<>(items, next < queries.size() ? Optional.of(String.valueOf(next)) : Optional.empty());
        }
    }

    private final class Verify implements VerifyPort {
        @Override
        public List<TrendSignal> verify(CallContext ctx, VerifyQuery q) {
            if (q.keywords().size() > MAX_VERIFY_KEYWORDS) {
                throw SpiException.invalidRequest(
                        TrendReasons.TOO_MANY_KEYWORDS,
                        "websearch verify accepts at most " + MAX_VERIFY_KEYWORDS + " keywords");
            }
            AiCallResult r = call(
                    ctx,
                    "trend.verify",
                    VERIFY_PROMPT,
                    Map.of(
                            "keywords", String.join("\n", q.keywords()),
                            "region", q.region(),
                            "from", day(q.window().from().toString()),
                            "to", day(q.window().to().toString())),
                    VERIFY_SCHEMA);
            Map<String, String> asked = new LinkedHashMap<>();
            q.keywords().forEach(k -> asked.put(DedupKeys.normalize(k), k));
            List<TrendSignal> out = new ArrayList<>();
            for (JsonNode res : read(r).path("results")) {
                String kw = asked.get(DedupKeys.normalize(res.path("keyword").asString("")));
                if (kw == null) {
                    continue;
                }
                List<Evidence> evidence = evidence(res.path("evidence"), List.of());
                out.add(new TrendSignal(
                        "",
                        DedupKeys.of("wv", DedupKeys.normalize(kw), q.region(), window(q.window())),
                        SignalKind.KEYWORD,
                        kw,
                        Optional.empty(),
                        Optional.empty(),
                        MetricType.MENTIONS,
                        Math.max(0, res.path("mentions").asLong(0)),
                        Optional.empty(),
                        evidence,
                        q.region(),
                        q.window().to(),
                        q.window()));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- AI 调用

    private AiCallResult call(CallContext ctx, String skill, String prompt, Map<String, String> vars, String schema) {
        int maxSearches = settings.websearchMaxSearches();
        ctx.budget().acquire("web_search", maxSearches);
        AiCallResult r;
        try {
            r = ai.complete(new AiCallCommand(
                    ctx.biz(),
                    ROLE,
                    skill,
                    prompt,
                    1,
                    vars,
                    Optional.of(schema),
                    settings.websearchModelTier(),
                    8192,
                    null,
                    List.of(AiServerTool.webSearch(maxSearches))));
        } catch (BizException e) {
            throw classify(e);
        }
        switch (r.outcome()) {
            case OK -> {
                return r;
            }
            case REFUSED -> throw SpiException.invalidRequest("websearch " + skill + ": model refused");
            default -> throw SpiException.retryable("websearch " + skill + ": " + r.outcome());
        }
    }

    static SpiException classify(BizException e) {
        String code = e.code();
        if (AgentError.AGT_AI_BUDGET_EXHAUSTED.code().equals(code)) {
            return SpiException.quotaExhausted("websearch: " + code);
        }
        if (AgentError.AGT_AI_DISABLED.code().equals(code)) {
            return SpiException.unsupported("websearch (" + code + ")");
        }
        if (AgentError.AGT_PII_IN_PROMPT.code().equals(code)
                || AgentError.AGT_PROMPT_VARIABLE_MISSING.code().equals(code)) {
            return SpiException.invalidRequest("websearch: " + code);
        }
        return SpiException.retryable("websearch: " + code);
    }

    private JsonNode read(AiCallResult r) {
        try {
            return json.readTree(r.text());
        } catch (RuntimeException e) {
            throw SpiException.retryable("websearch: unreadable AI output");
        }
    }

    static List<Evidence> evidence(JsonNode items, List<AiCitation> citations) {
        List<Evidence> out = new ArrayList<>();
        for (JsonNode e : items) {
            add(
                    out,
                    e.path("url").asString(""),
                    e.path("title").asString(""),
                    e.path("publisher").asString(""));
        }
        if (out.isEmpty()) {
            for (AiCitation c : citations) {
                add(out, c.url(), c.title(), "");
            }
        }
        return out.size() > 3 ? List.copyOf(out.subList(0, 3)) : out;
    }

    private static void add(List<Evidence> out, String url, String title, String publisher) {
        try {
            URI u = URI.create(url.strip());
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) {
                return;
            }
            if (out.stream().anyMatch(x -> x.url().equals(u.toString()))) {
                return;
            }
            out.add(new Evidence(u.toString(), TextGuards.dropIfPii(title), TextGuards.dropIfPii(publisher), ""));
        } catch (IllegalArgumentException ignored) {
            // 不合法的链接丢弃
        }
    }

    private static String day(String instant) {
        return instant.substring(0, 10);
    }

    private static String window(Window w) {
        return LocalDate.ofInstant(w.from(), SelectionSettings.BUSINESS_ZONE) + "|"
                + LocalDate.ofInstant(w.to().minusMillis(1), SelectionSettings.BUSINESS_ZONE);
    }

    /** 与 {@link SelectionSettings} 的检索式上限一致。 */
    static final class SelectionSettingsLimits {
        static final int MAX_QUERIES = 10;

        private SelectionSettingsLimits() {}
    }
}
