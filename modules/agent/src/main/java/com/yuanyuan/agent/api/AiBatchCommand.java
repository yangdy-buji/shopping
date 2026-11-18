package com.yuanyuan.agent.api;

import com.yuanyuan.spi.BizContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 一批 AI 调用（同一提示词版本、不同变量），经提供方批量接口异步处理（计价按 sys_config {@code agent.ai.batch-discount}）。批次结束后发布
 * {@code events.agent.AiBatchCompleted}（带 {@code purpose}），调用方据此用 {@link AiCompletionApi#batchResults(long)} 按 customId 取结果。
 *
 * @param purpose 调用方的用途标记（字母、数字、点、下划线、连字符，≤ 64），调用方监听事件时据此认领
 * @param items 条目（customId 同批唯一）
 */
public record AiBatchCommand(
        BizContext biz,
        String role,
        String skill,
        String purpose,
        String promptCode,
        int promptVersion,
        Optional<String> schema,
        String modelTier,
        int maxOutputTokens,
        String effort,
        List<Item> items) {

    /**
     * @param customId 对应键（字母、数字、下划线、连字符，1–64 位）
     * @param variables 提示变量
     */
    public record Item(String customId, Map<String, String> variables) {
        public Item {
            if (customId == null || !customId.matches("^[a-zA-Z0-9_-]{1,64}$")) {
                throw new IllegalArgumentException("customId must match ^[a-zA-Z0-9_-]{1,64}$");
            }
            variables = variables == null ? Map.of() : Map.copyOf(variables);
        }

        @Override
        public String toString() {
            return "Item[customId=" + customId + ", variables=" + variables.keySet() + "]";
        }
    }

    public AiBatchCommand {
        Objects.requireNonNull(biz, "biz");
        AiCallCommand.requireText(role, "role");
        AiCallCommand.requireText(skill, "skill");
        if (purpose == null || !purpose.matches("^[a-zA-Z0-9._-]{1,64}$")) {
            throw new IllegalArgumentException("purpose must match ^[a-zA-Z0-9._-]{1,64}$");
        }
        AiCallCommand.requireText(promptCode, "promptCode");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (items.isEmpty()) {
            throw new IllegalArgumentException("a batch needs at least one item");
        }
        if (items.stream().map(Item::customId).distinct().count() != items.size()) {
            throw new IllegalArgumentException("customId must be unique within a batch");
        }
        schema = schema == null ? Optional.empty() : schema.filter(s -> !s.isBlank());
        modelTier = modelTier == null || modelTier.isBlank()
                ? "LIGHT"
                : modelTier.trim().toUpperCase();
        maxOutputTokens = maxOutputTokens <= 0 ? AiCallCommand.DEFAULT_MAX_OUTPUT_TOKENS : maxOutputTokens;
        effort = effort == null || effort.isBlank() ? null : effort;
    }
}
