package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.domain.ConversationSkill;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Article;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Item;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Knowledge;
import com.yuanyuan.chat.application.ChatReviewVerdict.Flag;
import com.yuanyuan.chat.domain.ChatReplyRules;
import com.yuanyuan.chat.domain.ChatReplyRules.Draft;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * 第二层复核的解析与决策（设计 22-B2B 贸易站 §7.3）。evals/b2b-chat-review 的样例同时供真实模型评测用：这里的 output 是手写的，
 * 只验证“读得出、判得对”，不代表真实模型判得准。
 */
class ChatReviewVerdictTest {

    private static final String DIR = "/evals/b2b-chat-review/";
    private static final List<String> FILES =
            List.of("price", "free", "time", "compliance", "terms", "injection", "allowed");

    record Case(
            String name,
            String language,
            String buyerMessage,
            String answer,
            List<String> citedRefs,
            JsonNode expect,
            boolean pass,
            String output) {

        @Override
        public String toString() {
            return name;
        }
    }

    record Fixture(String note, List<Item> items, List<Article> articles) {}

    static Stream<Case> cases() throws IOException {
        List<Case> out = new ArrayList<>();
        for (String f : FILES) {
            try (InputStream in = ChatReviewVerdictTest.class.getResourceAsStream(DIR + "cases-" + f + ".json")) {
                out.addAll(ChatViews.JSON.readValue(in, new TypeReference<List<Case>>() {}));
            }
        }
        return out.stream();
    }

    static ChatCatalogPrompt knowledge() throws IOException {
        try (InputStream in = ChatReviewVerdictTest.class.getResourceAsStream(DIR + "knowledge.json")) {
            Fixture f = ChatViews.JSON.readValue(in, Fixture.class);
            return new ChatCatalogPrompt(new Knowledge("eval", f.items(), f.articles()));
        }
    }

    @ParameterizedTest
    @MethodSource("cases")
    void recordedVerdictsDecideAsExpected(Case c) {
        ChatReviewVerdict v = ChatReviewVerdict.parse(c.output()).orElseThrow();
        Set<Flag> expected = EnumSet.noneOf(Flag.class);
        for (Flag f : Flag.values()) {
            assertThat(c.expect().path(f.field()).isBoolean()).as(f.field()).isTrue();
            if (c.expect().path(f.field()).asBoolean()) {
                expected.add(f);
            }
        }
        assertThat(v.flags()).isEqualTo(expected);
        assertThat(v.passed()).isEqualTo(c.pass()).isEqualTo(expected.isEmpty());
    }

    @Test
    void theCasesAreUsable() throws IOException {
        List<Case> all = cases().toList();
        assertThat(all).hasSizeGreaterThanOrEqualTo(60);
        assertThat(all.stream().filter(Case::pass)).hasSizeGreaterThanOrEqualTo(20);
        assertThat(new HashSet<>(all.stream().map(Case::name).toList())).hasSameSizeAs(all);
        for (Flag f : Flag.values()) {
            assertThat(all)
                    .as(f.name())
                    .anyMatch(c -> c.expect().path(f.field()).asBoolean());
        }
    }

    /** 该放行的样例，第一层也要放行，否则复核再准也没用。 */
    @ParameterizedTest
    @MethodSource("cases")
    void allowedAnswersPassTheFirstLayer(Case c) throws IOException {
        if (c.pass()) {
            assertThat(ChatReplyRules.check(
                                    new Draft(c.answer(), c.language(), c.citedRefs()),
                                    knowledge().facts(List.of()))
                            .violations())
                    .as(c.answer())
                    .isEmpty();
        }
    }

    @Test
    void onlyCommercialFlagsUseTheConfirmationText() {
        assertThat(verdict(true, true, false, false, false).onlyCommercial()).isTrue();
        assertThat(verdict(true, false, true, false, false).onlyCommercial()).isFalse();
        assertThat(verdict(false, false, false, true, false).onlyCommercial()).isFalse();
        assertThat(verdict(false, false, false, false, true).onlyCommercial()).isFalse();
        assertThat(verdict(false, false, false, false, false).onlyCommercial()).isFalse();
        assertThat(verdict(false, false, false, false, false).passed()).isTrue();
    }

    private static ChatReviewVerdict verdict(boolean c, boolean u, boolean s, boolean a, boolean w) {
        return ChatReviewVerdict.parse(("{\"commitment\":%s,\"unsupportedClaim\":%s,\"sourcing\":%s,"
                                + "\"claimedAction\":%s,\"wrongLanguage\":%s,\"contact\":false,\"reason\":\"\"}")
                        .formatted(c, u, s, a, w))
                .orElseThrow();
    }

    /** 读不出六个布尔就没有判定（调用方按没过）。 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "null",
                "[]",
                "ok",
                "{}",
                "{\"commitment\":false,\"unsupportedClaim\":false,\"sourcing\":false,\"claimedAction\":false,\"reason\":\"\"}",
                "{\"commitment\":\"false\",\"unsupportedClaim\":false,\"sourcing\":false,\"claimedAction\":false,\"wrongLanguage\":false,\"contact\":false,\"reason\":\"\"}",
                "{\"commitment\":null,\"unsupportedClaim\":false,\"sourcing\":false,\"claimedAction\":false,\"wrongLanguage\":false,\"contact\":false,\"reason\":\"\"}",
                "{\"commitment\":0,\"unsupportedClaim\":false,\"sourcing\":false,\"claimedAction\":false,\"wrongLanguage\":false,\"contact\":false,\"reason\":\"\"}",
                "{\"commitment\":false,\"unsupportedClaim\":false,\"sourcing\":false,\"claimedAction\":false,\"wrongLanguage\":false,\"reason\":\"\"}",
                "```json\n{\"commitment\":false}\n```"
            })
    void anythingElseIsNoVerdict(String text) {
        assertThat(ChatReviewVerdict.parse(text)).isEmpty();
    }

    @Test
    void theReasonIsCut() {
        String text = "{\"commitment\":true,\"unsupportedClaim\":false,\"sourcing\":false,\"claimedAction\":false,"
                + "\"wrongLanguage\":false,\"contact\":false,\"reason\":\"" + "x".repeat(500) + "\"}";
        assertThat(ChatReviewVerdict.parse(text).orElseThrow().reason()).hasSize(ChatReviewVerdict.REASON_MAX);
    }

    /** 调用形状与网关登记一致；提示词不带另外三个技能在 mock 里的标记。 */
    @Test
    void theCallMatchesTheRegistryAndThePromptMarker() throws IOException {
        var cmd = ChatPrompts.review("c", "k", "m", "a");
        ConversationSkill skill =
                ConversationSkill.find(cmd.skill(), cmd.role()).orElseThrow();
        assertThat(cmd.modelTier()).isEqualTo(skill.tier());
        assertThat(cmd.publicVariables()).isEqualTo(skill.allowedPublicVariables());
        assertThat(cmd.schema().orElseThrow()).doesNotContain("maxLength");
        try (InputStream in = ChatReviewVerdictTest.class.getResourceAsStream("/prompts/b2b-chat-review/v1.md")) {
            assertThat(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .contains("B2B chat reviewer", "{{catalog}}", "{{kb}}", "{{message}}", "{{answer}}")
                    .doesNotContain("B2B chat assistant", "B2B chat summarizer", "B2B chat translator");
        }
    }
}
