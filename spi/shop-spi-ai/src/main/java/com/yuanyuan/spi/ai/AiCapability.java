package com.yuanyuan.spi.ai;

/** AI 模型能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code AiModelProviderTck} 校验）。 */
public enum AiCapability {
    /** 按 JSON Schema 约束输出（{@link CompletionRequest#outputJsonSchema()}）。 */
    STRUCTURED_OUTPUT,
    /** 系统提示缓存（{@link CompletionRequest#cacheSystemPrompt()}）。 */
    PROMPT_CACHE,
    /** 批量接口（{@link AiModelProvider#batches()}）。 */
    BATCH,
    /**
     * 服务端工具（契约 1.1，平台 SPI 计划 X1-1）：{@link CompletionRequest#serverTools()} 里的网页搜索 / 网页抓取由模型服务端执行，结果带
     * {@link CompletionResult#citations()} 与 {@link CompletionResult#serverToolUsage()}。不对应端口；没声明的提供方平台不发服务端工具。
     */
    SERVER_TOOLS
}
