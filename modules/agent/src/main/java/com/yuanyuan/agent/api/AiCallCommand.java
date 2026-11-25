package com.yuanyuan.agent.api;

import com.yuanyuan.spi.BizContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 一次 AI 调用（平台 SPI 计划 N1 步骤 3）。提示正文在仓库（{@code modules/agent/src/main/resources/prompts/<promptCode>/v<promptVersion>.md}），
 * 变量按 {@code {{名字}}} 替换；变量值不得含个人信息（网关拦截，{@link AgentError#AGT_PII_IN_PROMPT}）。
 *
 * @param biz 业务身份（花费按身份归集；选 AI 提供方的绑定沿身份树继承）
 * @param role 角色（如 {@code pricing}、{@code cs}；角色子预算 sys_config {@code agent.ai.role-budget.<role>}）
 * @param skill 技能（审计与花费归集）
 * @param promptCode 提示词编码
 * @param promptVersion 提示词版本（须已在 agt_prompt 登记）
 * @param variables 提示变量（只放内部 id、状态、金额、州、邮编前 3 位这类非个人信息）
 * @param schema 结构化输出的 JSON Schema；有值时输出按它校验，不合法记 INVALID_OUTPUT
 * @param modelTier 模型档位 {@code LIGHT} / {@code STANDARD}（模型名取 sys_config {@code agent.ai.model.<light|standard>}）
 * @param maxOutputTokens 输出上限（缺省 4096）
 * @param effort 推理力度 {@code low / medium / high / xhigh / max}，为空用提供方缺省
 * @param serverTools 服务端工具（平台 SPI 计划 X1-1；空表示不用；提供方没声明 SERVER_TOOLS 时 {@code AGT_AI_UNAVAILABLE}）
 * @param history 对话历史（B2B 对话，b2b-#21）：放在变量渲染出的末条 user 消息之前，首条必须 USER；缺省空。纳入输入哈希与预算估算，不回放 thinking
 * @param piiMode 个人信息模式，缺省 {@link PiiMode#STRICT}；CONVERSATION 只对 {@code domain.ConversationSkill} 登记的技能与角色开放
 * @param publicVariables 不做个人信息检查的变量名（目录、知识库这类公开文本），缺省空；只能是 ConversationSkill 登记的变量
 */
public record AiCallCommand(
        BizContext biz,
        String role,
        String skill,
        String promptCode,
        int promptVersion,
        Map<String, String> variables,
        Optional<String> schema,
        String modelTier,
        int maxOutputTokens,
        String effort,
        List<AiServerTool> serverTools,
        List<AiTurn> history,
        PiiMode piiMode,
        Set<String> publicVariables) {

    public static final int DEFAULT_MAX_OUTPUT_TOKENS = 4096;

    public AiCallCommand {
        Objects.requireNonNull(biz, "biz");
        requireText(role, "role");
        requireText(skill, "skill");
        requireText(promptCode, "promptCode");
        if (promptVersion <= 0) {
            throw new IllegalArgumentException("promptVersion must be positive");
        }
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        schema = schema == null ? Optional.empty() : schema.filter(s -> !s.isBlank());
        modelTier = modelTier == null || modelTier.isBlank()
                ? "STANDARD"
                : modelTier.trim().toUpperCase();
        if (!modelTier.equals("LIGHT") && !modelTier.equals("STANDARD")) {
            throw new IllegalArgumentException("modelTier must be LIGHT or STANDARD");
        }
        maxOutputTokens = maxOutputTokens <= 0 ? DEFAULT_MAX_OUTPUT_TOKENS : maxOutputTokens;
        effort = effort == null || effort.isBlank() ? null : effort;
        serverTools = serverTools == null ? List.of() : List.copyOf(serverTools);
        history = history == null ? List.of() : List.copyOf(history);
        if (!history.isEmpty() && history.getFirst().role() != AiTurn.Role.USER) {
            throw new IllegalArgumentException("history must start with a USER turn");
        }
        piiMode = piiMode == null ? PiiMode.STRICT : piiMode;
        publicVariables = publicVariables == null ? Set.of() : Set.copyOf(publicVariables);
    }

    /** N1 / X1-1 的形状（含服务端工具，不带历史；个人信息模式 STRICT）。 */
    public AiCallCommand(
            BizContext biz,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            Map<String, String> variables,
            Optional<String> schema,
            String modelTier,
            int maxOutputTokens,
            String effort,
            List<AiServerTool> serverTools) {
        this(
                biz,
                role,
                skill,
                promptCode,
                promptVersion,
                variables,
                schema,
                modelTier,
                maxOutputTokens,
                effort,
                serverTools,
                List.of(),
                PiiMode.STRICT,
                Set.of());
    }

    /** B2B 对话的形状：带历史与个人信息模式（不带服务端工具）。 */
    public AiCallCommand(
            BizContext biz,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            Map<String, String> variables,
            Optional<String> schema,
            String modelTier,
            int maxOutputTokens,
            String effort,
            List<AiTurn> history,
            PiiMode piiMode,
            Set<String> publicVariables) {
        this(
                biz,
                role,
                skill,
                promptCode,
                promptVersion,
                variables,
                schema,
                modelTier,
                maxOutputTokens,
                effort,
                List.of(),
                history,
                piiMode,
                publicVariables);
    }

    /** N1 的形状（不带服务端工具）。 */
    public AiCallCommand(
            BizContext biz,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            Map<String, String> variables,
            Optional<String> schema,
            String modelTier,
            int maxOutputTokens,
            String effort) {
        this(
                biz,
                role,
                skill,
                promptCode,
                promptVersion,
                variables,
                schema,
                modelTier,
                maxOutputTokens,
                effort,
                List.of());
    }

    /** 任务卡的入参形状（输出上限取缺省、推理力度用提供方缺省）。 */
    public AiCallCommand(
            BizContext biz,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            Map<String, String> variables,
            Optional<String> schema,
            String modelTier) {
        this(biz, role, skill, promptCode, promptVersion, variables, schema, modelTier, 0, null);
    }

    static void requireText(String v, String name) {
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    /** 不输出变量值。 */
    @Override
    public String toString() {
        return "AiCallCommand[biz=" + biz.identity().code() + ", role=" + role + ", skill=" + skill + ", prompt="
                + promptCode + "/v" + promptVersion + ", variables=" + variables.keySet() + ", tier=" + modelTier
                + (serverTools.isEmpty() ? "" : ", serverTools=" + serverTools.size())
                + (history.isEmpty() ? "" : ", history=" + history.size())
                + (piiMode == PiiMode.STRICT ? "" : ", piiMode=" + piiMode) + "]";
    }
}
