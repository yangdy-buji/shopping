package com.yuanyuan.channel.ai.infrastructure;

import com.yuanyuan.channel.ai.api.AiChannelApi.CallMeta;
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
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 经 Pandora Light-RPC 调 Octopus 的 {@code com.yuanyuan.mw.llm.completion.CompletionPort:1.0}（变更 ao-#1）。本应用只做 Consumer：代理由 Pandora
 * Starter 按 {@link RpcReference} 注入字段（只支持字段注入）。Pandora 关闭（{@code PANDORA_ENABLED} 不是 true，或 SAR 不可用被启动守卫关掉）时
 * 字段为空，调用即 {@code RETRYABLE}，网关记 FAILED 并返回 AGT_AI_UNAVAILABLE。
 *
 * <p>每次调用带签名的调用方（HMAC，见 Octopus 的 {@code CompletionSignatures}）；RPC 超时 = 连接的 timeout-ms + 15 秒（Octopus 侧还会转发到 us 集群）。
 * 日志只有操作、错误码与异常类型，不含提示词与输出。
 */
@Component
public class OctopusCompletionClient {

    private static final Logger log = LoggerFactory.getLogger(OctopusCompletionClient.class);

    /** 字段注解的超时：同步补全最长 290 秒 + 转发余量。 */
    static final long RPC_TIMEOUT_MS = 310_000;

    /** 一次调用的目标：调用方名、共享密钥、上游超时。 */
    public record Target(String appName, String secret, Duration timeout) {
        @Override
        public String toString() {
            return "Target[appName=" + appName + ", timeout=" + timeout + "]";
        }
    }

    @RpcReference(version = "1.0", timeoutMs = RPC_TIMEOUT_MS)
    private CompletionPort port;

    private final Clock clock;

    public OctopusCompletionClient() {
        this.clock = Clock.systemUTC();
    }

    /** 测试用：直接给端口（app 的集成测试以 @Primary 替换本 bean，不经 Pandora）。 */
    public OctopusCompletionClient(CompletionPort port, Clock clock) {
        this.port = port;
        this.clock = clock;
    }

    /** Pandora 已注入代理（不代表 Octopus 在线）。 */
    public boolean wired() {
        return port != null;
    }

    public CompletionResult complete(Target t, CompletionRequest request, CallMeta meta) {
        CompletionCall call =
                OctopusMapping.call(request, meta, (int) t.timeout().toSeconds());
        call.setCaller(caller(t));
        CompletionResponse res = invoke("complete", p -> p.complete(call));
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
        return invoke("submitBatch", p -> p.submitBatch(call));
    }

    public BatchStatus pollBatch(Target t, String batchId) {
        CompletionBatchRef ref = new CompletionBatchRef(caller(t), batchId);
        CompletionBatchStatus s = invoke("pollBatch", p -> p.pollBatch(ref));
        return OctopusMapping.status(s);
    }

    public List<BatchItemResult> batchResults(Target t, String batchId) {
        CompletionBatchRef ref = new CompletionBatchRef(caller(t), batchId);
        List<CompletionBatchItemResult> rows = invoke("batchResults", p -> p.batchResults(ref));
        return rows == null
                ? List.of()
                : rows.stream().map(OctopusMapping::item).toList();
    }

    private CompletionCaller caller(Target t) {
        return CompletionCaller.signed(t.appName(), UUID.randomUUID().toString(), clock.millis(), t.secret());
    }

    private <T> T invoke(String op, Function<CompletionPort, R<T>> call) {
        CompletionPort p = port;
        if (p == null) {
            throw SpiException.retryable(
                    "octopus unavailable: Pandora RPC is not enabled (PANDORA_ENABLED / PANDORA_SAR_PATH)");
        }
        R<T> r;
        try {
            r = call.apply(p);
        } catch (RuntimeException e) {
            log.warn("octopus {} rpc failed: {}", op, e.getClass().getSimpleName());
            throw OctopusMapping.rpcFailure(op, e);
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
