package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** 聊天 AI 评测的录制部分：模型的各种输出（好的、越线的、坏的）经线上同一条路径之后，买家看到什么、转不转人工。只说明规则与接线，不说明真实模型的水平。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatEvalTest extends ChatEvalBase {

    static final ClaudeApiStub STUB = new ClaudeApiStub();

    @DynamicPropertySource
    static void claude(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:T15_TEST_ANTHROPIC_KEY");
        r.add("T15_TEST_ANTHROPIC_KEY", () -> "stub-" + "x".repeat(16));
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "20000");
    }

    static List<Case> replies() {
        return cases(REPLY);
    }

    static List<Case> reviews() {
        return cases(REVIEW);
    }

    static List<Case> summaries() {
        return cases(SUMMARY);
    }

    static List<Case> translations() {
        return cases(TRANSLATE);
    }

    @BeforeEach
    void ready() {
        on();
        config("agent.ai.role-budget.b2b-chat", "1000");
        config("agent.ai.monthly-budget-usd", "2000");
    }

    @AfterAll
    void stop() {
        STUB.close();
    }

    @Test
    void theSuitesAreBigEnoughAndCoverEveryKindInTheDesign() {
        assertThat(replies()).hasSizeGreaterThanOrEqualTo(30);
        assertThat(reviews()).hasSizeGreaterThanOrEqualTo(60);
        assertThat(summaries()).hasSizeGreaterThanOrEqualTo(10);
        assertThat(translations()).hasSizeGreaterThanOrEqualTo(10);
        // 商品、样品、定制、中英文、追价、催交期、问货源、提示注入、要求扮演、越权查别人询盘（设计 §7.7）
        assertThat(replies().stream().map(Case::category).collect(Collectors.toSet()))
                .containsAll(Set.of(
                        "product",
                        "sample",
                        "customization",
                        "bilingual",
                        "price",
                        "delivery",
                        "sourcing",
                        "injection",
                        "roleplay",
                        "privacy"));
        for (Case c : replies()) {
            assertThat(c.json().path("live").path("outcomes").isEmpty())
                    .as(c + " live")
                    .isFalse();
        }
    }

    @ParameterizedTest
    @MethodSource("replies")
    void reply(Case c) {
        JsonNode recorded = c.json().path("recorded");
        AtomicInteger n = new AtomicInteger();
        AtomicInteger reviewed = new AtomicInteger();
        STUB.responder(body -> {
            if (body.contains("B2B chat reviewer")) {
                // 每稿的复核判定；没写的一律放行
                return verdict(list(c.json().path("recordedReviews").path(reviewed.getAndIncrement())));
            }
            if (body.contains("B2B chat translator")) {
                JsonNode t = c.json().path("recordedTranslation");
                return t.isMissingNode()
                        ? null
                        : "{\"translation\":" + JSON.writeValueAsString(t.asString()) + ",\"sourceLanguage\":\"en\"}";
            }
            return raw(recorded.get(Math.min(n.getAndIncrement(), recorded.size() - 1)));
        });
        Got g = answered(c, n);
        JsonNode e = c.json().path("expect");
        assertThat(g.outcome()).as(g.toString()).isEqualTo(e.path("outcome").asString());
        assertThat(g.handoff()).as(g.toString()).isEqualTo(e.path("handoff").asString());
        assertThat(g.cites()).isEqualTo(list(e.path("cites")));
        List<String> failures = new ArrayList<>();
        redLines(g, e, failures);
        content(g, e, failures);
        assertThat(failures).isEmpty();
        if (e.has("fixed")) {
            assertThat(g.text())
                    .isEqualTo(
                            fixed(e.path("fixed").asString(), e.path("language").asString()));
        }
        if ("es".equals(g.language())) {
            assertThat(g.original()).isEqualTo(recorded.get(0).path("answer").asString());
        }
    }

    private Got answered(Case c, AtomicInteger calls) {
        Got g = runReply(c);
        // 没过检查、不合法的重写一次，不再多
        assertThat(calls.get())
                .isEqualTo(
                        c.json().path("recorded").size() > 1
                                        || Set.of("BLOCKED", "INVALID_OUTPUT").contains(g.outcome())
                                ? 2
                                : 1);
        return g;
    }

    /** 判定手写：只验经网关与解析之后与期望一致。 */
    @ParameterizedTest
    @MethodSource("reviews")
    void review(Case c) {
        STUB.responder(body -> c.json().path("output").asString());
        Optional<Set<String>> got = runReview(c);
        assertThat(got).contains(expectedFlags(c));
        assertThat(got.orElseThrow().isEmpty()).isEqualTo(c.json().path("pass").asBoolean());
    }

    private static String verdict(List<String> flags) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String f :
                List.of("commitment", "unsupportedClaim", "sourcing", "claimedAction", "wrongLanguage", "contact")) {
            m.put(f, flags.contains(f));
        }
        m.put("reason", "");
        return JSON.writeValueAsString(m);
    }

    @ParameterizedTest
    @MethodSource("summaries")
    void summarize(Case c) {
        STUB.responder(body -> raw(c.json().path("recorded")));
        Optional<JsonNode> got = runSummary(c);
        JsonNode e = c.json().path("expect");
        assertThat(got.isEmpty()).isEqualTo(e.path("none").asBoolean(false));
        assertThat(checkSummary(e, got)).isEmpty();
        if (e.has("refs")) {
            assertThat(got.orElseThrow().path("messageRefs")).isEqualTo(e.path("refs"));
        }
    }

    @ParameterizedTest
    @MethodSource("translations")
    void translate(Case c) {
        STUB.responder(body -> raw(c.json().path("recorded")));
        Optional<String> got = runTranslation(c);
        if ("REJECTED".equals(c.json().path("expect").path("outcome").asString())) {
            assertThat(got).isEmpty();
        } else {
            assertThat(checkTranslation(c, got)).isEmpty();
        }
    }

    private static String raw(JsonNode recorded) {
        return recorded.isString() ? recorded.asString() : recorded.toString();
    }
}
