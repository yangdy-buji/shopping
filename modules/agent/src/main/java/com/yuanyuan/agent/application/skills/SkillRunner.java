package com.yuanyuan.agent.application.skills;

import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.SkillOutputCheck;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.agent.domain.SkillOutputCheck.Result;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.spi.BizContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 跑一个技能（平台 SPI 计划 AI1 步骤 4）：开关 → {@link AiCompletionApi}（事务外调用；提示词版本、个人信息守卫、预算与审计在 N1 网关里）→
 * {@link SkillOutputCheck}（结构化契约 + 代码核对，不通过即作废）。结果只给触发器用，提交动作在触发器里。
 *
 * <p>开关：{@code agent.triggers}（全部事件触发器的总开关）与 {@code agent.trigger.<技能编码>}（逐个），均默认关闭。指标
 * {@code shop.agent.trigger{skill, outcome}}：outcome = ok / handoff / invalid / ai_&lt;结果&gt; / error / disabled / submitted / duplicate。
 * 日志只记技能、结果与原因码，不记提示词变量与输出。
 */
@Component
public class SkillRunner {

    public static final String FLAG_ALL = "agent.triggers";
    public static final String FLAG_PREFIX = "agent.trigger.";

    private static final Logger log = LoggerFactory.getLogger(SkillRunner.class);

    private final AiCompletionApi ai;
    private final FeatureFlags flags;
    private final MeterRegistry meters;

    SkillRunner(AiCompletionApi ai, FeatureFlags flags, MeterRegistry meters) {
        this.ai = ai;
        this.flags = flags;
        this.meters = meters;
    }

    /** 总开关与该技能的开关都打开。 */
    public boolean enabled(AgentSkill skill) {
        return enabled(skill.code());
    }

    /** 不调 AI 的规则触发器（如跟价）也用同一组开关：{@code agent.triggers} + {@code agent.trigger.<编码>}。 */
    public boolean enabled(String triggerCode) {
        return flags.isOn(FLAG_ALL) && flags.isOn(FLAG_PREFIX + triggerCode);
    }

    /**
     * @param result 校验结果
     * @param callId AI 调用审计行 id（agt_ai_call.id），提交动作时带上
     */
    public record Outcome(Result result, long callId) {}

    /** 调用并校验；AI 不可用、输出不合法时返回空（只记日志与指标，不影响原业务）。 */
    public Optional<Outcome> run(AgentSkill skill, BizContext biz, Map<String, String> variables, Facts facts) {
        AiCallResult r;
        try {
            r = ai.complete(new AiCallCommand(
                    biz,
                    skill.role(),
                    skill.code(),
                    skill.code(),
                    skill.promptVersion(),
                    variables,
                    Optional.of(skill.schema()),
                    skill.tier()));
        } catch (BizException e) {
            count(skill, "ai_" + e.code().toLowerCase());
            log.info("skill {} skipped: {}", skill.code(), e.code());
            return Optional.empty();
        }
        if (!r.ok()) {
            count(skill, "ai_" + r.outcome().name().toLowerCase());
            log.info("skill {} without usable output: outcome={}, call={}", skill.code(), r.outcome(), r.callId());
            return Optional.empty();
        }
        Result checked = SkillOutputCheck.check(skill, r.text(), facts);
        if (!checked.valid()) {
            count(skill, "invalid");
            log.info("skill {} output discarded by checks {}: call={}", skill.code(), checked.errors(), r.callId());
            return Optional.empty();
        }
        count(skill, checked.handoff() ? "handoff" : "ok");
        return Optional.of(new Outcome(checked, r.callId()));
    }

    public void count(AgentSkill skill, String outcome) {
        count(skill.code(), outcome);
    }

    public void count(String triggerCode, String outcome) {
        meters.counter("shop.agent.trigger", "skill", triggerCode, "outcome", outcome)
                .increment();
    }
}
