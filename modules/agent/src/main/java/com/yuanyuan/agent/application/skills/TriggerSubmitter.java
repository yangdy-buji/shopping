package com.yuanyuan.agent.application.skills;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.infrastructure.ActionRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.spi.BizContext;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 触发器把技能结果提交到动作网关（平台 SPI 计划 AI1 步骤 4）：来源 {@code ROLE:<角色>}；幂等键用业务键（如 {@code cs.classify:<工单号>}），
 * 同一键已提交过的不再调 AI（{@link #alreadySubmitted}）；{@code taintedInput} = 本次读到的任何工具输出带外部文本（AGW 遗留 #544 ④，
 * platform-spi #566）。网关关闭或提交失败只记日志与指标，不影响原业务。
 */
@Component
public class TriggerSubmitter {

    /** 一期自营的业务身份（事件没带业务身份时用）。 */
    /** 缺省身份：本站点的自营身份（变更 cn-#3）。 */
    public static String defaultBiz() {
        return SiteIdentity.self();
    }

    private static final Logger log = LoggerFactory.getLogger(TriggerSubmitter.class);

    private final ActionGatewayApi gateway;
    private final ActionRepository repo;
    private final SkillRunner runner;
    private final JsonMapper json = JsonMapper.builder().build();

    TriggerSubmitter(ActionGatewayApi gateway, ActionRepository repo, SkillRunner runner) {
        this.gateway = gateway;
        this.repo = repo;
        this.runner = runner;
    }

    public static BizContext biz(String bizCode) {
        return BizContext.of(bizCode == null || bizCode.isBlank() ? defaultBiz() : bizCode);
    }

    public boolean gatewayOn() {
        return gateway.enabled();
    }

    public boolean alreadySubmitted(String idempotencyKey) {
        return repo.runByKey(idempotencyKey).isPresent();
    }

    /** 规则触发（不调 AI）的提交：来源 {@code ROLE:<角色>}，指标记在 {@code skill = <触发编码>} 下。 */
    public Optional<ActionSubmitResult> submitRule(
            String triggerCode, String role, String actionCode, BizContext biz, Object input, String idempotencyKey) {
        try {
            ActionSubmitResult r = gateway.submit(new ActionRequest(
                    actionCode,
                    biz,
                    json.writeValueAsString(input),
                    "ROLE:" + role,
                    null,
                    null,
                    idempotencyKey,
                    false));
            runner.count(triggerCode, r.duplicate() ? "duplicate" : "submitted");
            if (!r.errors().isEmpty()) {
                log.info("trigger {} submit {} rejected by validation {}", triggerCode, actionCode, r.errors());
            }
            return Optional.of(r);
        } catch (BizException e) {
            runner.count(triggerCode, "submit_" + e.code().toLowerCase());
            log.info("trigger {} could not submit {}: {}", triggerCode, actionCode, e.code());
            return Optional.empty();
        }
    }

    public Optional<ActionSubmitResult> submit(
            AgentSkill skill,
            String actionCode,
            BizContext biz,
            Object input,
            String evidence,
            long aiCallId,
            String idempotencyKey,
            boolean tainted) {
        try {
            ActionSubmitResult r = gateway.submit(new ActionRequest(
                    actionCode,
                    biz,
                    json.writeValueAsString(input),
                    "ROLE:" + skill.role(),
                    evidence,
                    aiCallId,
                    idempotencyKey,
                    tainted));
            runner.count(skill, r.duplicate() ? "duplicate" : "submitted");
            if (!r.errors().isEmpty()) {
                log.info("trigger {} submit {} rejected by validation {}", skill.code(), actionCode, r.errors());
            }
            return Optional.of(r);
        } catch (BizException e) {
            runner.count(skill, "submit_" + e.code().toLowerCase());
            log.info("trigger {} could not submit {}: {}", skill.code(), actionCode, e.code());
            return Optional.empty();
        }
    }
}
