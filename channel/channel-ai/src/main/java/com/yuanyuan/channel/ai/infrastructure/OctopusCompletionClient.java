package com.yuanyuan.channel.ai.infrastructure;

import com.yuanyuan.channel.ai.api.AiChannelApi.CallMeta;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import com.yuanyuan.mw.llm.R;
import com.yuanyuan.mw.llm.completion.CompletionBatchCall;
import com.yuanyuan.mw.llm.completion.CompletionBatchItem;
import com.yuanyuan.mw.llm.completion.CompletionBatchItemResult;
import com.yuanyuan.mw.llm.completion.CompletionBatchRef;
import com.yuanyuan.mw.llm.completion.CompletionBatchStatus;
import com.yuanyuan.mw.llm.completion.CompletionCall;
import com.yuanyuan.mw.llm.completion.CompletionCaller;
import com.yuanyuan.mw.llm.completion.CompletionPort;
import com.yuanyuan.mw.llm.completion.CompletionResponse;
import com.yuanyuan.mw.rpc.annotation.RpcReference;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * 经 Pandora Light-RPC 调 Octopus 的 {@code com.yuanyuan.mw.llm.completion.CompletionPort:1.0}（变更 ao-#1）。本应用只做 Consumer：代理由 Pandora
 * Starter 按 {@link RpcReference} 注入字段（只支持字段注入）。Pandora 关闭（{@code PANDORA_ENABLED} 不是 true，或 SAR 不可用被启动守卫关掉）时
 * 字段为空，调用即 {@code RETRYABLE}，网关记 FAILED 并返回 AGT_AI_UNAVAILABLE。
 *
 * <p>每次调用带签名的调用方（HMAC，见 Octopus 的 {@code CompletionSignatures}）。
 *
 * <p>超时与熔断（全局 review 2026-12-19 R-02）：Pandora 的超时只能写在字段注解上，对所有方法都是 310 秒；这里另按次设截止时间——
 * 同步补全 = 连接的 timeout-ms + 15 秒（Octopus 侧还会转发到 us 集群），批量的提交 / 查询 / 取结果 = 连接的 control-timeout-ms（缺省 30 秒）。
 * 到点不再等，按“结果未知”抛出（调用线程不再被一次慢调用占住 5 分钟）。再套一层渠道熔断（{@code shop.channel.breaker.octopus.*}，缺省
 * 1 分钟内失败率 50% 打开 30 秒）：Octopus 不可用时新请求直接按可重试失败返回，不排队等超时。
 * 日志只有操作、错误码与异常类型，不含提示词与输出。
 */
@Component
public class OctopusCompletionClient {

    private static final Logger log = LoggerFactory.getLogger(OctopusCompletionClient.class);

    /** 字段注解的超时：同步补全最长 290 秒 + 转发余量。 */
    static final long RPC_TIMEOUT_MS = 310_000;

    /** 熔断与指标里的渠道名。 */
    public static final String BREAKER_CHANNEL = "octopus";

    /** 同步补全在上游超时之外多等的转发余量。 */
    static final Duration FORWARD_MARGIN = Duration.ofSeconds(15);

    /** 批量提交 / 查询 / 取结果的缺省截止时间。 */
    public static final Duration DEFAULT_CONTROL_TIMEOUT = Duration.ofSeconds(30);

    /** 一次调用的目标：调用方名、共享密钥、上游超时、批量控制类调用的截止时间。 */
    public record Target(String appName, String secret, Duration timeout, Duration controlTimeout) {

        public Target(String appName, String secret, Duration timeout) {
            this(appName, secret, timeout, DEFAULT_CONTROL_TIMEOUT);
        }

        @Override
        public String toString() {
            return "Target[appName=" + appName + ", timeout=" + timeout + "]";
        }
    }

    @RpcReference(version = "1.0", timeoutMs = RPC_TIMEOUT_MS)
    private CompletionPort port;

    private final Clock clock;

    /** 渠道熔断；为空时不熔断（单测直接构造时）。 */
    private volatile ChannelCircuitBreaker breaker;

    public OctopusCompletionClient() {
        this.clock = Clock.systemUTC();
    }

    /** 测试用：直接给端口（app 的集成测试以 @Primary 替换本 bean，不经 Pandora）。 */
    public OctopusCompletionClient(CompletionPort port, Clock clock) {
        this.port = port;
        this.clock = clock;
    }

    /** 装上渠道熔断（{@code OctopusBreakerConfiguration} 在启动时调用）。 */
    public void useBreaker(ChannelCircuitBreaker breaker) {
        this.breaker = breaker;
    }

    /** 这个失败是否说明 Octopus 不可用（计入熔断失败率）：可重试与结果未知；参数错、鉴权失败等业务结果不算。 */
    public static boolean outage(Throwable t) {
        return t instanceof SpiException e
                && (e.kind() == SpiException.Kind.RETRYABLE || e.kind() == SpiException.Kind.UNKNOWN_OUTCOME);
    }

    /** 熔断打开时抛出的异常：与 Octopus 不可用同样是可重试失败，网关的降级路径不用改。 */
    public static SpiException breakerOpen() {
        return SpiException.retryable("octopus unavailable: circuit breaker is open");
    }

    /** Pandora 已注入代理（不代表 Octopus 在线）。 */
    public boolean wired() {
        return port != null;
    }

    public CompletionResult complete(Target t, CompletionRequest request, CallMeta meta) {
        CompletionCall call =
                OctopusMapping.call(request, meta, (int) t.timeout().toSeconds());
        call.setCaller(caller(t));
        CompletionResponse res = invoke("complete", t.timeout().plus(FORWARD_MARGIN), p -> p.complete(call));
        return OctopusMapping.result(res);
    }

    public String submitBatch(Target t, List<BatchItem> items, CallMeta meta) {
        if (items == null || items.isEmpty()) {
            throw SpiException.invalidRequest("a batch needs at least one item");
        }
        CompletionBatchCall call = new CompletionBatchCall();
        call.setCaller(caller(t));
        call.setBizCode(meta == null ? null : meta.bizCode());
        List<CompletionBatchItem> out = new ArrayList<>();
        for (BatchItem item : items) {
            out.add(new CompletionBatchItem(item.customId(), OctopusMapping.call(item.request(), meta, (int)
                    t.timeout().toSeconds())));
        }
        call.setItems(out);
        return invoke("submitBatch", t.controlTimeout(), p -> p.submitBatch(call));
    }

    public BatchStatus pollBatch(Target t, String batchId) {
        CompletionBatchRef ref = new CompletionBatchRef(caller(t), batchId);
        CompletionBatchStatus s = invoke("pollBatch", t.controlTimeout(), p -> p.pollBatch(ref));
        return OctopusMapping.status(s);
    }

    public List<BatchItemResult> batchResults(Target t, String batchId) {
        CompletionBatchRef ref = new CompletionBatchRef(caller(t), batchId);
        List<CompletionBatchItemResult> rows = invoke("batchResults", t.controlTimeout(), p -> p.batchResults(ref));
        return rows == null
                ? List.of()
                : rows.stream().map(OctopusMapping::item).toList();
    }

    private CompletionCaller caller(Target t) {
        return CompletionCaller.signed(t.appName(), UUID.randomUUID().toString(), clock.millis(), t.secret());
    }

    private <T> T invoke(String op, Duration deadline, Function<CompletionPort, R<T>> call) {
        CompletionPort p = port;
        if (p == null) {
            // 没接线不是 Octopus 的故障，不进熔断
            throw SpiException.retryable(
                    "octopus unavailable: Pandora RPC is not enabled (PANDORA_ENABLED / PANDORA_SAR_PATH)");
        }
        ChannelCircuitBreaker b = breaker;
        return b == null ? invokeOnce(op, deadline, p, call) : b.call(() -> invokeOnce(op, deadline, p, call));
    }

    /** 在单独的虚拟线程上发起调用，调用线程最多等到截止时间；超时按结果未知处理（上游可能已受理）。 */
    private <T> T invokeOnce(String op, Duration deadline, CompletionPort p, Function<CompletionPort, R<T>> call) {
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        FutureTask<R<T>> task = new FutureTask<>(() -> {
            if (mdc != null) {
                MDC.setContextMap(mdc);
            }
            return call.apply(p);
        });
        Thread.ofVirtual().name("octopus-" + op).start(task);
        R<T> r;
        try {
            r = task.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            log.warn("octopus {} timed out after {} ms", op, deadline.toMillis());
            throw SpiException.unknownOutcome("octopus " + op + " timed out", e);
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("octopus " + op + " interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error err) {
                throw err;
            }
            RuntimeException cause =
                    e.getCause() instanceof RuntimeException re ? re : new IllegalStateException(e.getCause());
            log.warn("octopus {} rpc failed: {}", op, cause.getClass().getSimpleName());
            throw OctopusMapping.rpcFailure(op, cause);
        }
        if (r == null) {
            throw SpiException.unknownOutcome("octopus " + op + " returned nothing", null);
        }
        if (!r.isSuccess()) {
            log.info("octopus {} rejected: code={}", op, r.getErrorCode());
            throw OctopusMapping.failure(op, r.getErrorCode());
        }
        return r.getData();
    }
}
