package com.yuanyuan.spi.ai;

import java.util.Objects;
import java.util.Optional;

/**
 * 批量里一条请求的结果。
 *
 * @param customId 对应 {@link BatchItem#customId()}
 * @param outcome 结果类型
 * @param result 成功时的补全结果（含用量）
 * @param errorType 失败时提供方的错误类型（如 {@code invalid_request_error}），给运维看，不含请求内容
 */
public record BatchItemResult(String customId, Outcome outcome, Optional<CompletionResult> result, String errorType) {

    public enum Outcome {
        SUCCEEDED,
        ERRORED,
        CANCELED,
        EXPIRED
    }

    public BatchItemResult {
        Objects.requireNonNull(customId, "customId");
        Objects.requireNonNull(outcome, "outcome");
        result = result == null ? Optional.empty() : result;
        if (outcome == Outcome.SUCCEEDED && result.isEmpty()) {
            throw new IllegalArgumentException("a succeeded item carries its result");
        }
        errorType = errorType == null ? "" : errorType;
    }
}
