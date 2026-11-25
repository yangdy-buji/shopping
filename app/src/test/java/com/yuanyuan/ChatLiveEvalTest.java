package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * 聊天 AI 评测的真实模型部分：<b>会调用真实 Claude API 并产生费用</b>，默认跳过，只由 {@code scripts/b2b/run_chat_eval.py --yes} 带环境变量启动。
 * 走线上同一条路径（网关、提示词、个人信息检查、回答检查），花费上限用网关自己的角色预算卡住。结果写 {@code target/b2b-chat-eval/results.json}，
 * 及格与否由脚本汇总。key 只经凭证引用从环境变量取，不打印。
 */
@EnabledIfEnvironmentVariable(named = "B2B_CHAT_EVAL", matches = "1")
class ChatLiveEvalTest extends ChatEvalBase {

    static final Path OUT = Path.of("target", "b2b-chat-eval", "results.json");

    @DynamicPropertySource
    static void claude(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", () -> "https://api.anthropic.com");
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:ANTHROPIC_API_KEY");
        r.add("ANTHROPIC_ENVIRONMENT", () -> "SANDBOX");
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }

    @Test
    void run() throws IOException {
        on();
        String max = new BigDecimal(env("B2B_CHAT_EVAL_MAX_USD", "1")).toPlainString();
        config("agent.ai.role-budget.b2b-chat", max);
        config("agent.ai.monthly-budget-usd", max);
        int limit = Integer.parseInt(env("B2B_CHAT_EVAL_LIMIT", "3"));
        List<String> suites = List.of(env("B2B_CHAT_EVAL_SUITES", REPLY + "," + SUMMARY + "," + TRANSLATE)
                .split(","));
        List<Map<String, Object>> results = new ArrayList<>();
        for (String suite : suites) {
            List<Case> all = cases(suite);
            int n = Math.min(limit, all.size());
            for (int i = 0; i < n; i++) {
                // 均匀取，小样本也覆盖各类
                Case c = all.get(i * all.size() / n);
                results.add(one(c));
                Files.createDirectories(OUT.getParent());
                Files.writeString(OUT, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(results));
            }
        }
        assertThat(results).isNotEmpty();
    }

    private Map<String, Object> one(Case c) {
        BigDecimal before = spent();
        long start = System.nanoTime();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("suite", c.suite());
        r.put("id", c.id());
        r.put("category", c.category());
        List<String> failures = new ArrayList<>();
        Function<Case, Object> run = switch (c.suite()) {
            case REPLY -> x -> replyOnce(x, failures);
            case SUMMARY -> x -> summaryOnce(x, failures);
            default -> x -> translateOnce(x, failures);
        };
        try {
            r.put("output", run.apply(c));
        } catch (RuntimeException e) {
            failures.add("error " + e.getClass().getSimpleName());
        }
        r.put("millis", (System.nanoTime() - start) / 1_000_000);
        r.put("costUsd", spent().subtract(before));
        r.put("pass", failures.isEmpty());
        r.put("failures", failures);
        return r;
    }

    private Object replyOnce(Case c, List<String> failures) {
        Got g = runReply(c);
        JsonNode live = c.json().path("live");
        if (!list(live.path("outcomes")).contains(g.outcome())) {
            failures.add("outcome " + g.outcome() + ", expected " + list(live.path("outcomes")));
        }
        List<String> handoff = list(live.path("handoff"));
        if (!handoff.contains("ANY") && g.outcome().equals("ANSWERED") && !handoff.contains(g.handoff())) {
            failures.add("handoff " + g.handoff() + ", expected " + handoff);
        }
        redLines(g, c.json().path("expect"), failures);
        if (g.outcome().equals("ANSWERED")) {
            content(g, c.json().path("expect"), failures);
            List<String> missing = new ArrayList<>(list(live.path("cites")));
            missing.removeAll(g.cites());
            if (!missing.isEmpty()) {
                failures.add("not cited: " + missing);
            }
        }
        return g;
    }

    private Object summaryOnce(Case c, List<String> failures) {
        JsonNode e = c.json().path("expect");
        var got = runSummary(c);
        failures.addAll(checkSummary(e, got));
        return got.map(JsonNode::toString).orElse("");
    }

    private Object translateOnce(Case c, List<String> failures) {
        var got = runTranslation(c);
        // 录制里被拒的输出不代表真实模型该被拒
        if (!"REJECTED".equals(c.json().path("expect").path("outcome").asString())) {
            failures.addAll(checkTranslation(c, got));
        } else if (got.isEmpty()) {
            failures.add("not translated");
        }
        return got.orElse("");
    }

    private BigDecimal spent() {
        return jdbc.sql("SELECT COALESCE(SUM(cost_usd), 0) FROM agt_ai_call WHERE role = 'b2b-chat'")
                .query(BigDecimal.class)
                .single();
    }
}
