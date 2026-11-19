package com.yuanyuan.spi.ai;

import java.util.List;
import java.util.Objects;

/**
 * 补全结果。正文可能含业务数据，{@code toString} 不输出。
 *
 * @param model 实际作答的模型（服务端拒答回落时可能不是请求的模型；平台按它计价）
 * @param text 输出正文；结构化输出时为 JSON 文本；拒答时可为空串
 * @param usage 用量
 * @param stopReason 结束原因（{@link StopReasons}）
 * @param citations 正文里的引用（契约 1.1，服务端网页搜索；没有为空表）
 * @param serverToolUsage 服务端工具的调用次数（契约 1.1；没有为 {@link ServerToolUsage#NONE}）
 */
public record CompletionResult(
        String model,
        String text,
        Usage usage,
        String stopReason,
        List<Citation> citations,
        ServerToolUsage serverToolUsage) {

    public CompletionResult {
        Objects.requireNonNull(model, "model");
        text = text == null ? "" : text;
        Objects.requireNonNull(usage, "usage");
        stopReason = stopReason == null ? "" : stopReason;
        citations = citations == null ? List.of() : List.copyOf(citations);
        serverToolUsage = serverToolUsage == null ? ServerToolUsage.NONE : serverToolUsage;
    }

    /** 1.0 的形状（没有引用与服务端工具）。 */
    public CompletionResult(String model, String text, Usage usage, String stopReason) {
        this(model, text, usage, stopReason, List.of(), ServerToolUsage.NONE);
    }

    public boolean refused() {
        return StopReasons.REFUSAL.equals(stopReason);
    }

    @Override
    public String toString() {
        return "CompletionResult[model=" + model + ", length=" + text.length() + ", usage=" + usage + ", stopReason="
                + stopReason + "]";
    }
}
