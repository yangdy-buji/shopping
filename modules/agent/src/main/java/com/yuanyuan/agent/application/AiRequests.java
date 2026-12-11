package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiServerTool;
import com.yuanyuan.agent.api.AiTurn;
import com.yuanyuan.agent.api.PiiMode;
import com.yuanyuan.agent.domain.ConversationSkill;
import com.yuanyuan.agent.domain.PiiGuard;
import com.yuanyuan.agent.domain.PromptTemplate;
import com.yuanyuan.channel.ai.api.AiChannelApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.Message;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.ai.ServerTool;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 请求组装与个人信息守卫（纯函数；从 {@link AiModelGateway} 拆出，iteration-5 #887）。 */
final class AiRequests {

    private AiRequests() {}

    static BizException piiBlocked(PiiGuard.Finding f) {
        return new BizException(
                AgentError.AGT_PII_IN_PROMPT,
                AgentError.AGT_PII_IN_PROMPT.defaultMessage(),
                Map.of("variable", f.variable(), "kind", f.kind().name()));
    }

    static PromptTemplate render(PromptTemplate template, Map<String, String> variables) {
        try {
            return template.render(variables);
        } catch (IllegalArgumentException e) {
            throw new BizException(AgentError.AGT_PROMPT_VARIABLE_MISSING);
        }
    }

    /**
     * 个人信息模式与公开变量只对 {@link ConversationSkill} 登记的技能 + 角色开放（b2b-#21）；公开变量还要在该技能的名单里。
     * 批量调用没有这两个入参，一律 STRICT；对话历史同理只有同步调用支持。
     */
    static void requirePiiModeAllowed(AiCallCommand cmd) {
        // 登记的聊天技能档位固定（回复 / 总结 STANDARD，翻译 LIGHT）；不符是编码错误，不是模式越权
        ConversationSkill.byCode(cmd.skill()).ifPresent(cs -> {
            if (!cs.tier().equals(cmd.modelTier())) {
                throw new IllegalArgumentException(
                        "skill " + cs.code() + " must use model tier " + cs.tier() + ", got " + cmd.modelTier());
            }
        });
        if (cmd.piiMode() == PiiMode.STRICT && cmd.publicVariables().isEmpty()) {
            return;
        }
        Optional<ConversationSkill> allowed = ConversationSkill.find(cmd.skill(), cmd.role());
        if (allowed.isEmpty() || !allowed.get().allowedPublicVariables().containsAll(cmd.publicVariables())) {
            throw new BizException(
                    AgentError.AGT_PII_MODE_NOT_ALLOWED,
                    AgentError.AGT_PII_MODE_NOT_ALLOWED.defaultMessage(),
                    Map.of("skill", cmd.skill(), "role", cmd.role()));
        }
    }

    /** 变量与历史按同一模式检查；历史命中报「history.<序号>」。 */
    static Optional<PiiGuard.Finding> checkPii(AiCallCommand cmd) {
        Optional<PiiGuard.Finding> f = PiiGuard.check(cmd.variables(), cmd.piiMode(), cmd.publicVariables());
        if (f.isPresent()) {
            return f;
        }
        for (int i = 0; i < cmd.history().size(); i++) {
            String key = "history." + i;
            Optional<PiiGuard.Finding> h =
                    PiiGuard.check(Map.of(key, cmd.history().get(i).text()), cmd.piiMode(), Set.of());
            if (h.isPresent()) {
                return h;
            }
        }
        return Optional.empty();
    }

    /** 输入哈希与预算估算用的全文：无历史时与原来完全一致，有历史时把各轮按顺序接在后面。 */
    static String withHistory(String fullText, List<AiTurn> history) {
        if (history.isEmpty()) {
            return fullText;
        }
        // 每轮带长度前缀，轮次边界不会因正文里的换行而混淆
        StringBuilder sb = new StringBuilder(fullText).append("\n=== history ===");
        for (AiTurn t : history) {
            sb.append('\n')
                    .append(t.role())
                    .append(':')
                    .append(t.text().length())
                    .append(':')
                    .append(t.text());
        }
        return sb.toString();
    }

    static CompletionRequest request(
            String tier,
            String model,
            PromptTemplate rendered,
            List<AiTurn> history,
            Optional<String> schema,
            int maxTokens,
            String effort) {
        List<Message> messages = new ArrayList<>();
        for (AiTurn t : history) {
            messages.add(new Message(Message.Role.valueOf(t.role().name()), t.text()));
        }
        messages.add(Message.user(rendered.user()));
        return new CompletionRequest(
                ModelTier.valueOf(tier),
                Optional.of(model),
                rendered.system(),
                !rendered.system().isEmpty(),
                messages,
                schema,
                maxTokens,
                effort);
    }

    static List<ServerTool> serverTools(List<AiServerTool> tools) {
        return tools.stream()
                .map(t -> new ServerTool(ServerTool.Type.valueOf(t.type()), t.maxUses(), t.allowedDomains()))
                .toList();
    }

    /** 给 Octopus 的统计信息：业务身份、角色、技能与提示词编码@版本（不含正文与变量）。 */
    static AiChannelApi.CallMeta meta(BizContext biz, String role, String skill, String promptCode, int version) {
        return new AiChannelApi.CallMeta(biz.identity().code(), role, skill, promptCode + "@" + version);
    }
}
