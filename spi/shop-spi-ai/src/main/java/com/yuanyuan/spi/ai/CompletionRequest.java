package com.yuanyuan.spi.ai;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 一次补全请求（与提供方无关）。提示词与消息可能含业务数据，{@code toString} 不输出它们。
 *
 * @param modelTier 模型档位：{@link ModelTier#STANDARD} 重任务、{@link ModelTier#LIGHT} 轻任务
 * @param model 平台指定的模型名（平台从 sys_config 解析档位得到）；为空时包按档位取连接参数里的缺省模型
 * @param systemPrompt 系统提示，可为空串
 * @param cacheSystemPrompt 系统提示是否加缓存标记（提示缓存；同一技能反复调用时省钱）
 * @param messages 对话消息，至少一条，第一条须是 {@link Message.Role#USER}
 * @param outputJsonSchema 结构化输出的 JSON Schema（JSON 文本）；有值时 {@link CompletionResult#text()} 是符合它的 JSON
 * @param maxOutputTokens 输出 token 上限（正数）
 * @param effort 推理力度 {@code low / medium / high / xhigh / max}，为空用提供方缺省
 * @param serverTools 服务端工具（契约 1.1；空表示不用，只发给声明了 {@link AiCapability#SERVER_TOOLS} 的提供方）
 */
public record CompletionRequest(
        ModelTier modelTier,
        Optional<String> model,
        String systemPrompt,
        boolean cacheSystemPrompt,
        List<Message> messages,
        Optional<String> outputJsonSchema,
        int maxOutputTokens,
        String effort,
        List<ServerTool> serverTools) {

    /** 合法的推理力度。 */
    public static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");

    public CompletionRequest {
        Objects.requireNonNull(modelTier, "modelTier");
        model = model == null ? Optional.empty() : model.filter(m -> !m.isBlank());
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (messages.isEmpty() || messages.getFirst().role() != Message.Role.USER) {
            throw new IllegalArgumentException("messages must start with a user message");
        }
        outputJsonSchema = outputJsonSchema == null ? Optional.empty() : outputJsonSchema.filter(s -> !s.isBlank());
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens must be positive");
        }
        if (effort != null && !effort.isBlank() && !EFFORTS.contains(effort)) {
            throw new IllegalArgumentException("unknown effort: " + effort);
        }
        effort = effort == null || effort.isBlank() ? null : effort;
        serverTools = serverTools == null ? List.of() : List.copyOf(serverTools);
    }

    /** 1.0 的形状（不带服务端工具）。 */
    public CompletionRequest(
            ModelTier modelTier,
            Optional<String> model,
            String systemPrompt,
            boolean cacheSystemPrompt,
            List<Message> messages,
            Optional<String> outputJsonSchema,
            int maxOutputTokens,
            String effort) {
        this(
                modelTier,
                model,
                systemPrompt,
                cacheSystemPrompt,
                messages,
                outputJsonSchema,
                maxOutputTokens,
                effort,
                List.of());
    }

    /** 同一请求加上服务端工具。 */
    public CompletionRequest withServerTools(List<ServerTool> tools) {
        return new CompletionRequest(
                modelTier,
                model,
                systemPrompt,
                cacheSystemPrompt,
                messages,
                outputJsonSchema,
                maxOutputTokens,
                effort,
                tools);
    }

    /** 是否用了服务端工具。 */
    public boolean usesServerTools() {
        return !serverTools.isEmpty();
    }

    /** 只有一条用户消息的请求。 */
    public static CompletionRequest of(
            ModelTier tier,
            String model,
            String systemPrompt,
            boolean cacheSystemPrompt,
            String userText,
            String outputJsonSchema,
            int maxOutputTokens,
            String effort) {
        return new CompletionRequest(
                tier,
                Optional.ofNullable(model),
                systemPrompt,
                cacheSystemPrompt,
                List.of(Message.user(userText)),
                Optional.ofNullable(outputJsonSchema),
                maxOutputTokens,
                effort);
    }

    public boolean structured() {
        return outputJsonSchema.isPresent();
    }

    /** 不输出提示词、消息与 schema 正文。 */
    @Override
    public String toString() {
        return "CompletionRequest[tier=" + modelTier + ", model=" + model.orElse("") + ", messages=" + messages.size()
                + ", cacheSystemPrompt=" + cacheSystemPrompt + ", structured=" + structured() + ", maxOutputTokens="
                + maxOutputTokens + ", effort=" + effort
                + (serverTools.isEmpty() ? "" : ", serverTools=" + serverTools.size())
                + "]";
    }
}
