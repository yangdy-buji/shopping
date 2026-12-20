package com.yuanyuan.channel.ai.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.channel.ai.api.AiChannelApi.CallMeta;
import com.yuanyuan.mw.llm.R;
import com.yuanyuan.mw.llm.completion.CompletionBatchCall;
import com.yuanyuan.mw.llm.completion.CompletionBatchItemResult;
import com.yuanyuan.mw.llm.completion.CompletionBatchRef;
import com.yuanyuan.mw.llm.completion.CompletionBatchStatus;
import com.yuanyuan.mw.llm.completion.CompletionCall;
import com.yuanyuan.mw.llm.completion.CompletionCitation;
import com.yuanyuan.mw.llm.completion.CompletionErrors;
import com.yuanyuan.mw.llm.completion.CompletionPort;
import com.yuanyuan.mw.llm.completion.CompletionResponse;
import com.yuanyuan.mw.llm.completion.CompletionSignatures;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.Message;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.ai.ServerTool;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** 映射（请求全部字段、结果、批量）、调用方签名、错误码与 RPC 异常的分类、Pandora 未启用（变更 ao-#1）。 */
class OctopusCompletionClientTest {

    static final String SECRET = "unit-secret";
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T10:00:00Z"), ZoneOffset.UTC);
    static final OctopusCompletionClient.Target TARGET =
            new OctopusCompletionClient.Target("shopping", SECRET, Duration.ofSeconds(120));
    static final CallMeta META = new CallMeta("self.voyageseek.2b", "b2b-chat", "b2b-chat-reply", "b2b-chat-reply@2");

    /** 记录收到的调用，按函数应答。 */
    static class FakePort implements CompletionPort {
        final List<Object> calls = new ArrayList<>();
        Function<CompletionCall, R<CompletionResponse>> complete = c -> R.success(response("claude-sonnet-5-5"));
        RuntimeException throwing;

        @Override
        public R<CompletionResponse> complete(CompletionCall call) {
            calls.add(call);
            if (throwing != null) {
                throw throwing;
            }
            return complete.apply(call);
        }

        @Override
        public R<String> submitBatch(CompletionBatchCall call) {
            calls.add(call);
            return R.success("msgbatch_1");
        }

        @Override
        public R<CompletionBatchStatus> pollBatch(CompletionBatchRef ref) {
            calls.add(ref);
            return R.success(new CompletionBatchStatus("msgbatch_1", "ENDED", 0, 1, 1, 0, 0));
        }

        @Override
        public R<List<CompletionBatchItemResult>> batchResults(CompletionBatchRef ref) {
            calls.add(ref);
            return R.success(List.of(
                    new CompletionBatchItemResult("a", "SUCCEEDED", response("claude-haiku-5-5"), ""),
                    new CompletionBatchItemResult("b", "ERRORED", null, "invalid_request_error"),
                    new CompletionBatchItemResult("c", "SUCCEEDED", null, "")));
        }
    }

    static CompletionResponse response(String model) {
        CompletionResponse r = new CompletionResponse();
        r.setModel(model);
        r.setText("{\"a\":1}");
        r.setStopReason("end_turn");
        r.setInputTokens(100);
        r.setOutputTokens(20);
        r.setCacheReadTokens(50);
        r.setCacheWriteTokens(7);
        r.setWebSearchRequests(2);
        r.setCitations(List.of(new CompletionCitation("https://x.example/a", null, "cited")));
        return r;
    }

    FakePort port = new FakePort();
    OctopusCompletionClient client = new OctopusCompletionClient(port, CLOCK);

    static CompletionRequest request() {
        return new CompletionRequest(
                ModelTier.STANDARD,
                Optional.empty(),
                "system text",
                true,
                List.of(
                        new Message(Message.Role.USER, "q1"),
                        new Message(Message.Role.ASSISTANT, "a1"),
                        new Message(Message.Role.USER, "q2")),
                Optional.of("{\"type\":\"object\"}"),
                900,
                "high",
                List.of(new ServerTool(ServerTool.Type.WEB_SEARCH, 3, List.of("example.com"))));
    }

    @Test
    void completeMapsEveryFieldAndSignsTheCaller() {
        CompletionResult r = client.complete(TARGET, request(), META);

        CompletionCall sent = (CompletionCall) port.calls.get(0);
        assertThat(sent.getModelTier()).isEqualTo("STANDARD");
        assertThat(sent.getModel()).isNull();
        assertThat(sent.getSystemPrompt()).isEqualTo("system text");
        assertThat(sent.isCacheSystemPrompt()).isTrue();
        assertThat(sent.getMessages())
                .extracting(m -> m.getRole() + ":" + m.getText())
                .containsExactly("user:q1", "assistant:a1", "user:q2");
        assertThat(sent.getOutputJsonSchema()).isEqualTo("{\"type\":\"object\"}");
        assertThat(sent.getMaxOutputTokens()).isEqualTo(900);
        assertThat(sent.getEffort()).isEqualTo("high");
        assertThat(sent.getServerTools()).singleElement().satisfies(t -> {
            assertThat(t.getType()).isEqualTo("WEB_SEARCH");
            assertThat(t.getMaxUses()).isEqualTo(3);
            assertThat(t.getAllowedDomains()).containsExactly("example.com");
        });
        assertThat(sent.getTimeoutSeconds()).isEqualTo(120);
        assertThat(sent.getBizCode()).isEqualTo("self.voyageseek.2b");
        assertThat(sent.getSkill()).isEqualTo("b2b-chat-reply");
        assertThat(sent.getPromptRef()).isEqualTo("b2b-chat-reply@2");
        assertThat(sent.isForwarded()).isFalse();
        assertThat(sent.getCaller().getAppName()).isEqualTo("shopping");
        assertThat(sent.getCaller().getTimestampMillis()).isEqualTo(CLOCK.millis());
        assertThat(CompletionSignatures.verify(SECRET, sent.getCaller())).isTrue();

        assertThat(r.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(r.text()).isEqualTo("{\"a\":1}");
        assertThat(r.usage().inputTokens()).isEqualTo(100);
        assertThat(r.usage().cacheReadTokens()).isEqualTo(50);
        assertThat(r.usage().cacheWriteTokens()).isEqualTo(7);
        assertThat(r.serverToolUsage().webSearchRequests()).isEqualTo(2);
        assertThat(r.citations()).singleElement().satisfies(c -> {
            assertThat(c.url()).isEqualTo("https://x.example/a");
            assertThat(c.title()).isEmpty();
        });
        assertThat(r.refused()).isFalse();
    }

    @Test
    void refusalStopReasonIsARefusedResult() {
        port.complete = c -> {
            CompletionResponse res = response("claude-sonnet-5-5");
            res.setStopReason("refusal");
            return R.success(res);
        };
        assertThat(client.complete(TARGET, request(), META).refused()).isTrue();
    }

    @Test
    void octopusErrorCodesMapToSpiKinds() {
        assertKind(CompletionErrors.CALLER_FORBIDDEN, SpiException.Kind.AUTH_FAILED);
        assertKind(CompletionErrors.UPSTREAM_AUTH, SpiException.Kind.AUTH_FAILED);
        assertKind(CompletionErrors.INVALID_REQUEST, SpiException.Kind.INVALID_REQUEST);
        assertKind(CompletionErrors.QUOTA_EXHAUSTED, SpiException.Kind.QUOTA_EXHAUSTED);
        assertKind(CompletionErrors.RATE_LIMITED, SpiException.Kind.RATE_LIMITED);
        assertKind(CompletionErrors.UPSTREAM_RETRYABLE, SpiException.Kind.RETRYABLE);
        assertKind(CompletionErrors.CLUSTER_UNAVAILABLE, SpiException.Kind.RETRYABLE);
        assertKind(CompletionErrors.UNKNOWN_OUTCOME, SpiException.Kind.UNKNOWN_OUTCOME);
        assertKind("SOMETHING_NEW", SpiException.Kind.UNKNOWN_OUTCOME);
    }

    private void assertKind(String code, SpiException.Kind kind) {
        port.complete = c -> R.fail(code, "prompt text must not leak");
        SpiException e = catchThrowableOfType(SpiException.class, () -> client.complete(TARGET, request(), META));
        assertThat(e.kind()).as(code).isEqualTo(kind);
        assertThat(e.getMessage()).contains(code).doesNotContain("prompt text");
    }

    @Test
    void rpcTimeoutIsUnknownOutcomeOtherRpcFailuresAreRetryable() {
        port.throwing = new IllegalStateException("rpc request timeout after 310000ms");
        assertThat(catchThrowableOfType(SpiException.class, () -> client.complete(TARGET, request(), META))
                        .kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        port.throwing = new IllegalStateException("No provider found for CompletionPort:1.0");
        assertThat(catchThrowableOfType(SpiException.class, () -> client.complete(TARGET, request(), META))
                        .kind())
                .isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    void pandoraNotWiredIsRetryableWithoutACall() {
        OctopusCompletionClient unwired = new OctopusCompletionClient(null, CLOCK);
        assertThat(unwired.wired()).isFalse();
        SpiException e = catchThrowableOfType(SpiException.class, () -> unwired.complete(TARGET, request(), META));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    /** 全局 review 2026-12-19 R-02：按次截止时间，到点不再等，按结果未知处理。 */
    @Test
    void aCallPastItsDeadlineIsUnknownOutcomeAndDoesNotKeepTheCallerWaiting() {
        java.util.concurrent.CountDownLatch never = new java.util.concurrent.CountDownLatch(1);
        port.complete = c -> {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return R.success(response("claude-sonnet-5-5"));
        };
        // 上游超时 0 秒 + 15 秒余量太久，直接用批量控制类调用的截止时间验证：这里给 complete 一个很短的目标
        OctopusCompletionClient.Target shortTarget = new OctopusCompletionClient.Target(
                "shopping", SECRET, Duration.ofMillis(50).minus(OctopusCompletionClient.FORWARD_MARGIN));
        long started = System.nanoTime();
        SpiException e = catchThrowableOfType(SpiException.class, () -> client.complete(shortTarget, request(), META));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        never.countDown();
    }

    @Test
    void batchControlCallsUseTheirOwnShortDeadline() {
        java.util.concurrent.CountDownLatch never = new java.util.concurrent.CountDownLatch(1);
        port.throwing = null;
        FakePort slow = new FakePort() {
            @Override
            public R<com.yuanyuan.mw.llm.completion.CompletionBatchStatus> pollBatch(
                    com.yuanyuan.mw.llm.completion.CompletionBatchRef ref) {
                try {
                    never.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.pollBatch(ref);
            }
        };
        OctopusCompletionClient c = new OctopusCompletionClient(slow, CLOCK);
        // 上游超时 120 秒，控制类调用 50 毫秒就不再等
        OctopusCompletionClient.Target t =
                new OctopusCompletionClient.Target("shopping", SECRET, Duration.ofSeconds(120), Duration.ofMillis(50));
        SpiException e = catchThrowableOfType(SpiException.class, () -> c.pollBatch(t, "b-1"));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        never.countDown();
    }

    @Test
    void breakerOpensAfterRepeatedOutagesAndRejectsWithoutCalling() {
        port.throwing = new IllegalStateException("connection refused");
        client.useBreaker(new com.yuanyuan.common.resilience.ChannelCircuitBreaker(
                OctopusCompletionClient.BREAKER_CHANNEL,
                new com.yuanyuan.common.resilience.ChannelCircuitBreaker.Settings(
                        true, Duration.ofMinutes(1), 50f, 4, Duration.ofSeconds(30), 1),
                OctopusCompletionClient::outage,
                OctopusCompletionClient::breakerOpen,
                null));
        for (int i = 0; i < 4; i++) {
            assertThat(catchThrowableOfType(SpiException.class, () -> client.complete(TARGET, request(), META))
                            .kind())
                    .isEqualTo(SpiException.Kind.RETRYABLE);
        }
        int callsBefore = port.calls.size();
        SpiException rejected =
                catchThrowableOfType(SpiException.class, () -> client.complete(TARGET, request(), META));
        assertThat(rejected.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(rejected.getMessage()).contains("circuit breaker");
        assertThat(port.calls).hasSize(callsBefore); // 打开后不再发出请求
    }

    @Test
    void businessRejectionsDoNotCountAsOutage() {
        assertThat(OctopusCompletionClient.outage(SpiException.invalidRequest("bad")))
                .isFalse();
        assertThat(OctopusCompletionClient.outage(SpiException.authFailed("no")))
                .isFalse();
        assertThat(OctopusCompletionClient.outage(SpiException.retryable("down")))
                .isTrue();
        assertThat(OctopusCompletionClient.outage(SpiException.unknownOutcome("timeout", null)))
                .isTrue();
    }

    @Test
    void responseWithoutModelIsUnknownOutcome() {
        port.complete = c -> R.success(new CompletionResponse());
        assertThat(catchThrowableOfType(SpiException.class, () -> client.complete(TARGET, request(), META))
                        .kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    void batchSubmitPollAndResults() {
        String id =
                client.submitBatch(TARGET, List.of(new BatchItem("a", request()), new BatchItem("b", request())), META);
        assertThat(id).isEqualTo("msgbatch_1");
        CompletionBatchCall sent = (CompletionBatchCall) port.calls.get(0);
        assertThat(sent.getItems()).extracting(i -> i.getCustomId()).containsExactly("a", "b");
        assertThat(sent.getBizCode()).isEqualTo("self.voyageseek.2b");
        assertThat(CompletionSignatures.verify(SECRET, sent.getCaller())).isTrue();

        BatchStatus s = client.pollBatch(TARGET, id);
        assertThat(s.state()).isEqualTo(BatchStatus.State.ENDED);
        assertThat(s.ended()).isTrue();

        List<BatchItemResult> results = client.batchResults(TARGET, id);
        assertThat(results).extracting(BatchItemResult::customId).containsExactly("a", "b", "c");
        assertThat(results.get(0).outcome()).isEqualTo(BatchItemResult.Outcome.SUCCEEDED);
        assertThat(results.get(0).result())
                .get()
                .extracting(CompletionResult::model)
                .isEqualTo("claude-haiku-5-5");
        assertThat(results.get(1).outcome()).isEqualTo(BatchItemResult.Outcome.ERRORED);
        assertThat(results.get(1).errorType()).isEqualTo("invalid_request_error");
        assertThat(results.get(2).outcome()).as("成功却没有结果按失败算").isEqualTo(BatchItemResult.Outcome.ERRORED);
    }

    @Test
    void targetToStringHidesTheSecret() {
        assertThat(TARGET.toString()).doesNotContain(SECRET);
    }
}
