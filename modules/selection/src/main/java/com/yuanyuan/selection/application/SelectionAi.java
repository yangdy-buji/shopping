package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCitation;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiServerTool;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.selection.domain.DedupKeys;
import com.yuanyuan.spi.BizContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 流水线调 AI 的唯一入口（经 agent 的 {@link AiCompletionApi}：预算、审计、个人信息守卫都在网关；平台 SPI 计划 X2）。角色 {@code selector}，
 * 业务身份 {@code self.vsmall.2c}。网关的错误不抛出，换成结果码供调用方降级：{@code DISABLED}、{@code BUDGET_EXHAUSTED}、
 * {@code PII_BLOCKED}、{@code UNAVAILABLE}，其余为 {@code AiOutcome} 名（只有 OK 的正文可用）。不在事务里调用。
 */
@Component
class SelectionAi {

    private static final Logger log = LoggerFactory.getLogger(SelectionAi.class);

    static final String ROLE = "selector";

    static BizContext biz() {
        return BizContext.of(SiteIdentity.self());
    }

    /** 一次调用的结果（失败时 text 为空串）。 */
    record Reply(
            String outcome,
            String text,
            String model,
            List<AiCitation> citations,
            BigDecimal costUsd,
            Long callId,
            String inputHash) {
        boolean ok() {
            return "OK".equals(outcome);
        }
    }

    private final AiCompletionApi ai;

    SelectionAi(AiCompletionApi ai) {
        this.ai = ai;
    }

    Reply complete(
            String skill,
            String promptCode,
            Map<String, String> variables,
            String schema,
            String tier,
            int maxOutputTokens,
            int webSearches) {
        String hash = inputHash(promptCode, variables);
        try {
            AiCallResult r = ai.complete(new AiCallCommand(
                    biz(),
                    ROLE,
                    skill,
                    promptCode,
                    1,
                    variables,
                    Optional.of(schema),
                    tier,
                    maxOutputTokens,
                    null,
                    webSearches > 0 ? List.of(AiServerTool.webSearch(webSearches)) : List.of()));
            return new Reply(
                    r.outcome().name(),
                    r.ok() ? r.text() : "",
                    r.model(),
                    r.citations(),
                    r.costUsd(),
                    r.callId(),
                    hash);
        } catch (BizException e) {
            String outcome = classify(e.code());
            log.warn("selection AI {} not available: {}", skill, e.code());
            return new Reply(outcome, "", "", List.of(), BigDecimal.ZERO, null, hash);
        }
    }

    static String classify(String code) {
        if (AgentError.AGT_AI_DISABLED.code().equals(code)) {
            return "DISABLED";
        }
        if (AgentError.AGT_AI_BUDGET_EXHAUSTED.code().equals(code)) {
            return "BUDGET_EXHAUSTED";
        }
        if (AgentError.AGT_PII_IN_PROMPT.code().equals(code)) {
            return "PII_BLOCKED";
        }
        return "UNAVAILABLE";
    }

    /** 提示变量的 SHA-256（变量名排序；同一输入稳定）。 */
    static String inputHash(String promptCode, Map<String, String> variables) {
        StringBuilder sb = new StringBuilder(promptCode);
        new TreeMap<>(variables)
                .forEach((k, v) -> sb.append('\n').append(k).append('=').append(v));
        return DedupKeys.sha256(sb.toString());
    }
}
