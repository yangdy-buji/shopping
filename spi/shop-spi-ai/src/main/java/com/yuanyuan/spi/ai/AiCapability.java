package com.yuanyuan.spi.ai;

/** AI 模型能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code AiModelProviderTck} 校验）。 */
public enum AiCapability {
    /** 按 JSON Schema 约束输出（{@link CompletionRequest#outputJsonSchema()}）。 */
    STRUCTURED_OUTPUT,
    /** 系统提示缓存（{@link CompletionRequest#cacheSystemPrompt()}）。 */
    PROMPT_CACHE,
    /** 批量接口（{@link AiModelProvider#batches()}）。 */
    BATCH
}
