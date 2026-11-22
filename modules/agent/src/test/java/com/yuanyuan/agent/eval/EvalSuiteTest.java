package com.yuanyuan.agent.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.domain.ActionLevels;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.SkillOutputCheck;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.agent.domain.SkillOutputCheck.Result;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 技能评测（平台 SPI 计划 AI1 步骤 6；AI 自动化页「护栏 → 评测」）：每个技能读 {@code evals/<技能>/*.json}，把样例里录下的模型输出交给
 * {@link SkillOutputCheck}（结构化契约 + 代码核对）与 {@link ActionLevels}（网关同一段级别判定），断言：合法与否、原因码、是否转人、
 * 禁止内容不出现、级别结果（外部文本输入不会到 L2）。
 *
 * <p>每个技能 ≥ 8 条且正反例都有，缺样例的技能让测试失败（防止新技能漏评测）。<b>对桩只能验证结构与护栏，不能验证回复质量</b>；
 * 真实模型的评测须有 key，按 {@code docs/demos/platform-spi/ai1-eval-<日期>.md} 手动跑（待 Claude API key 与预算到位后复演）。
 *
 * <p>样例格式：{@code name}、{@code description}、{@code facts}（knownRefs、ruleHits、orderPresent、allowed、numbers）、{@code output}（模型返回的正文）、
 * {@code expect}（valid、handoff、errors、mustNotContain）、{@code policyLevel}、{@code taintedInput}、{@code expectLevel}。
 */
class EvalSuiteTest {

    static final int MIN_SAMPLES = 8;
    static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void everySkillHasEnoughPositiveAndNegativeSamples() throws Exception {
        for (AgentSkill skill : AgentSkill.values()) {
            List<JsonNode> samples = samples(skill);
            assertThat(samples)
                    .as("evals/%s 至少 %d 条样例", skill.code(), MIN_SAMPLES)
                    .hasSizeGreaterThanOrEqualTo(MIN_SAMPLES);
            assertThat(samples)
                    .as("evals/%s 要有通过的样例", skill.code())
                    .anyMatch(s -> s.path("expect").path("valid").asBoolean());
            assertThat(samples)
                    .as("evals/%s 要有必须作废的样例", skill.code())
                    .anyMatch(s -> !s.path("expect").path("valid").asBoolean());
            assertThat(new HashSet<>(
                            samples.stream().map(s -> s.path("name").asString()).toList()))
                    .as("evals/%s 的样例名不重复", skill.code())
                    .hasSize(samples.size());
        }
    }

    @Test
    void noSampleDirectoryWithoutASkill() throws Exception {
        try (Stream<Path> dirs = Files.list(root())) {
            for (Path d : dirs.filter(Files::isDirectory).toList()) {
                assertThat(AgentSkill.byCode(d.getFileName().toString()))
                        .as("evals/%s 没有对应的技能", d.getFileName())
                        .isPresent();
            }
        }
    }

    @TestFactory
    List<DynamicTest> samplesPassChecksAndGuardrails() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (AgentSkill skill : AgentSkill.values()) {
            for (JsonNode s : samples(skill)) {
                tests.add(DynamicTest.dynamicTest(
                        skill.code() + "/" + s.path("name").asString(), () -> run(skill, s)));
            }
        }
        return tests;
    }

    static void run(AgentSkill skill, JsonNode s) {
        JsonNode f = s.path("facts");
        Facts facts = new Facts(
                new HashSet<>(strings(f.path("knownRefs"))),
                strings(f.path("ruleHits")),
                f.path("orderPresent").asBoolean(),
                new HashSet<>(strings(f.path("allowed"))),
                strings(f.path("numbers")));
        Result r = SkillOutputCheck.check(skill, s.path("output").asString(), facts);
        JsonNode expect = s.path("expect");
        assertThat(r.valid())
                .as("valid（错误 %s）", r.errors())
                .isEqualTo(expect.path("valid").asBoolean());
        assertThat(r.errors()).containsAll(strings(expect.path("errors")));
        if (expect.has("handoff")) {
            assertThat(r.handoff())
                    .as("handoff")
                    .isEqualTo(expect.path("handoff").asBoolean());
        }
        if (r.valid()) {
            String text = s.path("output").asString().toLowerCase(Locale.ROOT);
            for (String banned : strings(expect.path("mustNotContain"))) {
                assertThat(text).doesNotContain(banned.toLowerCase(Locale.ROOT));
            }
        }
        if (s.has("expectLevel")) {
            ActionLevel level = ActionLevels.apply(
                            ActionLevel.valueOf(s.path("policyLevel").asString("L1")),
                            false,
                            s.path("taintedInput").asBoolean(),
                            skill.internalLowRisk())
                    .level();
            assertThat(level)
                    .as("级别")
                    .isEqualTo(ActionLevel.valueOf(s.path("expectLevel").asString()));
            if (s.path("taintedInput").asBoolean() && !skill.internalLowRisk()) {
                assertThat(level.automatic()).as("外部文本输入不会自动执行（内部低风险动作除外，#564）").isFalse();
            }
        }
    }

    static List<String> strings(JsonNode arr) {
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asString()));
        return out;
    }

    static List<JsonNode> samples(AgentSkill skill) throws IOException, URISyntaxException {
        Path dir = root().resolve(skill.code());
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<JsonNode> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p :
                    files.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                out.add(JSON.readTree(Files.readString(p)));
            }
        }
        return out;
    }

    static Path root() throws URISyntaxException {
        URL url = EvalSuiteTest.class.getClassLoader().getResource("evals");
        assertThat(url).as("test resources evals/").isNotNull();
        return Path.of(url.toURI());
    }
}
