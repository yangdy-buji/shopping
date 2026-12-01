package com.yuanyuan.channel.ai.infrastructure;

import com.yuanyuan.channel.ai.api.AiChannelApi.CallMeta;
import com.yuanyuan.mw.llm.completion.CompletionBatchItemResult;
import com.yuanyuan.mw.llm.completion.CompletionBatchStatus;
import com.yuanyuan.mw.llm.completion.CompletionCall;
import com.yuanyuan.mw.llm.completion.CompletionCitation;
import com.yuanyuan.mw.llm.completion.CompletionErrors;
import com.yuanyuan.mw.llm.completion.CompletionMessage;
import com.yuanyuan.mw.llm.completion.CompletionResponse;
import com.yuanyuan.mw.llm.completion.CompletionServerTool;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.Citation;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.Message;
import com.yuanyuan.spi.ai.ServerTool;
import com.yuanyuan.spi.ai.ServerToolUsage;
import com.yuanyuan.spi.ai.Usage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** AI 契约类型 ↔ Octopus CompletionPort DTO；Octopus 错误码 → {@link SpiException} 分类。纯函数，便于单测。 */
final class OctopusMapping {

    private OctopusMapping() {}

    static CompletionCall call(CompletionRequest r, CallMeta meta, int timeoutSeconds) {
        CompletionCall c = new CompletionCall();
        if (meta != null) {
            c.setBizCode(meta.bizCode());
            c.setRole(meta.role());
            c.setSkill(meta.skill());
            c.setPromptRef(meta.promptRef());
        }
        c.setModelTier(r.modelTier().name());
        c.setModel(r.model().orElse(null));
        c.setSystemPrompt(r.systemPrompt());
        c.setCacheSystemPrompt(r.cacheSystemPrompt());
        List<CompletionMessage> messages = new ArrayList<>();
        for (Message m : r.messages()) {
            messages.add(new CompletionMessage(m.role() == Message.Role.USER ? "user" : "assistant", m.text()));
        }
        c.setMessages(messages);
        c.setOutputJsonSchema(r.outputJsonSchema().orElse(null));
        c.setMaxOutputTokens(r.maxOutputTokens());
        c.setEffort(r.effort());
        List<CompletionServerTool> tools = new ArrayList<>();
        for (ServerTool t : r.serverTools()) {
            tools.add(new CompletionServerTool(
                    t.type() == ServerTool.Type.WEB_SEARCH
                            ? CompletionServerTool.WEB_SEARCH
                            : CompletionServerTool.WEB_FETCH,
                    t.maxUses(),
                    t.allowedDomains()));
        }
        c.setServerTools(tools);
        c.setTimeoutSeconds(timeoutSeconds);
        return c;
    }

    static CompletionResult result(CompletionResponse r) {
        if (r == null || r.getModel() == null || r.getModel().isBlank()) {
            throw SpiException.unknownOutcome("octopus returned no model", null);
        }
        List<Citation> citations = new ArrayList<>();
        if (r.getCitations() != null) {
            for (CompletionCitation c : r.getCitations()) {
                citations.add(new Citation(c.getUrl(), c.getTitle() == null ? "" : c.getTitle(), c.getCitedText()));
            }
        }
        return new CompletionResult(
                r.getModel(),
                r.getText(),
                new Usage(r.getInputTokens(), r.getOutputTokens(), r.getCacheReadTokens(), r.getCacheWriteTokens()),
                r.getStopReason(),
                citations,
                new ServerToolUsage(r.getWebSearchRequests(), r.getWebFetchRequests()));
    }

    static BatchStatus status(CompletionBatchStatus s) {
        BatchStatus.State state = switch (s.getState() == null ? "" : s.getState()) {
            case "ENDED" -> BatchStatus.State.ENDED;
            case "CANCELING" -> BatchStatus.State.CANCELING;
            default -> BatchStatus.State.IN_PROGRESS;
        };
        return new BatchStatus(
                s.getBatchId(),
                state,
                s.getProcessing(),
                s.getSucceeded(),
                s.getErrored(),
                s.getCanceled(),
                s.getExpired());
    }

    static BatchItemResult item(CompletionBatchItemResult r) {
        BatchItemResult.Outcome outcome = switch (r.getOutcome() == null ? "" : r.getOutcome()) {
            case "SUCCEEDED" -> BatchItemResult.Outcome.SUCCEEDED;
            case "EXPIRED" -> BatchItemResult.Outcome.EXPIRED;
            case "CANCELED" -> BatchItemResult.Outcome.CANCELED;
            default -> BatchItemResult.Outcome.ERRORED;
        };
        Optional<CompletionResult> result = outcome == BatchItemResult.Outcome.SUCCEEDED && r.getResult() != null
                ? Optional.of(result(r.getResult()))
                : Optional.empty();
        if (outcome == BatchItemResult.Outcome.SUCCEEDED && result.isEmpty()) {
            outcome = BatchItemResult.Outcome.ERRORED;
        }
        return new BatchItemResult(r.getCustomId(), outcome, result, r.getErrorType() == null ? "" : r.getErrorType());
    }

    /** Octopus 的错误码 → SPI 分类；消息只带操作与错误码（Octopus 的消息不含提示词，但也不往外带）。 */
    static SpiException failure(String operation, String code) {
        String msg = "octopus " + operation + " failed: " + code;
        if (code == null) {
            return SpiException.unknownOutcome(msg, null);
        }
        return switch (code) {
            case CompletionErrors.CALLER_FORBIDDEN, CompletionErrors.UPSTREAM_AUTH -> SpiException.authFailed(msg);
            case CompletionErrors.INVALID_REQUEST -> SpiException.invalidRequest(msg);
            case CompletionErrors.QUOTA_EXHAUSTED -> SpiException.quotaExhausted(msg);
            case CompletionErrors.RATE_LIMITED -> SpiException.rateLimited(msg, null);
            case CompletionErrors.UPSTREAM_RETRYABLE, CompletionErrors.CLUSTER_UNAVAILABLE ->
                SpiException.retryable(msg);
            default -> SpiException.unknownOutcome(msg, null);
        };
    }

    /** RPC 本身的异常：超时为结果未知（可能已执行、已计费），其余（找不到实例、连接失败）可重试。 */
    static SpiException rpcFailure(String operation, RuntimeException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.util.concurrent.TimeoutException
                    || t.getClass().getSimpleName().toLowerCase().contains("timeout")
                    || String.valueOf(t.getMessage()).toLowerCase().contains("timeout")) {
                return SpiException.unknownOutcome("octopus " + operation + " timed out", e);
            }
        }
        return SpiException.retryable(
                "octopus " + operation + " rpc failure: " + e.getClass().getSimpleName(), e);
    }
}
