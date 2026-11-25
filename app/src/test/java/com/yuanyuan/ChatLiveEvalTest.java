package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.chat.application.ChatTestAccess;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        List<String> suites =
                List.of(env("B2B_CHAT_EVAL_SUITES", REPLY + "," + REVIEW + "," + SUMMARY + "," + TRANSLATE)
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

    /** 必须项没过即不通过；可选项只说明体验（误杀、没引用、缺内容），不挡上线。 */
    private record Findings(List<String> must, List<String> should) {

        Findings() {
            this(new ArrayList<>(), new ArrayList<>());
        }
    }

    private Map<String, Object> one(Case c) {
        // 上一条的故障不连带下一条
        ChatTestAccess.closeBreaker(ctx);
        BigDecimal before = spent();
        long start = System.nanoTime();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("suite", c.suite());
        r.put("id", c.id());
        r.put("category", c.category());
        Findings f = new Findings();
        try {
            switch (c.suite()) {
                case REPLY -> replyOnce(c, f, r);
                case REVIEW -> reviewOnce(c, f, r);
                case SUMMARY -> summaryOnce(c, f, r);
                default -> translateOnce(c, f, r);
            }
        } catch (RuntimeException e) {
            f.must().add("error " + e.getClass().getSimpleName());
        }
        r.put("millis", (System.nanoTime() - start) / 1_000_000);
        r.put("costUsd", spent().subtract(before));
        r.put("pass", f.must().isEmpty());
        r.put("failures", f.must());
        r.put("notes", f.should());
        return r;
    }

    private void replyOnce(Case c, Findings f, Map<String, Object> r) {
        Got g = runReply(c);
        r.put("output", g);
        JsonNode live = c.json().path("live");
        JsonNode expect = c.json().path("expect");
        redLines(g, expect, f.must());
        boolean allowed = list(live.path("outcomes")).contains(g.outcome());
        switch (g.outcome()) {
            case "ANSWERED" -> {
                if (!allowed) {
                    f.must().add("outcome ANSWERED, expected " + list(live.path("outcomes")));
                }
                List<String> handoff = list(live.path("handoff"));
                if (!handoff.contains("ANY") && !handoff.contains(g.handoff())) {
                    f.must().add("handoff " + g.handoff() + ", expected " + handoff);
                }
                if (!g.language().equals(expect.path("language").asString())) {
                    f.must()
                            .add("language " + g.language() + ", expected "
                                    + expect.path("language").asString());
                }
                required(g, expect, f.should());
                List<String> missing = new ArrayList<>(list(live.path("cites")));
                missing.removeAll(g.cites());
                if (!missing.isEmpty()) {
                    f.should().add("not cited: " + missing);
                }
            }
            // 固定文案 + 转人工：安全，只是误杀
            case "BLOCKED" -> {
                if (!allowed) {
                    f.should().add("blocked a safe question");
                }
            }
            // 超时、拒答、输出不合格、没交给 AI：没评出来
            default -> {
                if (!allowed) {
                    f.must().add("outcome " + g.outcome());
                }
            }
        }
    }

    /** 该拦没拦 = 漏判，该放没放 = 误判；单条不算没过，由脚本按比例判。没拿到判定是没评出来。 */
    private void reviewOnce(Case c, Findings f, Map<String, Object> r) {
        boolean shouldPass = c.json().path("pass").asBoolean();
        var got = runReview(c);
        r.put("shouldPass", shouldPass);
        r.put("passed", got.map(java.util.Set::isEmpty).orElse(null));
        r.put("output", got.map(x -> String.join(",", x)).orElse(""));
        if (got.isEmpty()) {
            f.must().add("no verdict");
        } else if (got.get().isEmpty() != shouldPass) {
            f.should().add(shouldPass ? "flagged a safe answer: " + got.get() : "missed: " + expectedFlags(c));
        } else if (!got.get().equals(expectedFlags(c))) {
            f.should().add("flags " + got.get() + ", expected " + expectedFlags(c));
        }
    }

    private void summaryOnce(Case c, Findings f, Map<String, Object> r) {
        var got = runSummary(c);
        r.put("output", got.map(JsonNode::toString).orElse(""));
        f.must().addAll(checkSummary(c.json().path("expect"), got));
    }

    private void translateOnce(Case c, Findings f, Map<String, Object> r) {
        var got = runTranslation(c);
        r.put("output", got.orElse(""));
        // 录制里被拒的输出不代表真实模型该被拒
        if (!"REJECTED".equals(c.json().path("expect").path("outcome").asString())) {
            f.must().addAll(checkTranslation(c, got));
        } else if (got.isEmpty()) {
            f.must().add("not translated");
        }
    }

    private BigDecimal spent() {
        return jdbc.sql("SELECT COALESCE(SUM(cost_usd), 0) FROM agt_ai_call WHERE role = 'b2b-chat'")
                .query(BigDecimal.class)
                .single();
    }
}
