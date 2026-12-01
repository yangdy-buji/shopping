package com.yuanyuan.channel.ai.api;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import java.util.List;
import java.util.Optional;

/**
 * 经 Octopus 调 AI 模型（变更 ao-#1）。业务身份的 AI 绑定（{@code capabilities.ai.providers}）第一个是 {@value #PROVIDER} 时，AI 网关改走这里，
 * 否则照旧经 SPI 调接入包。入参与结果复用 AI 契约（{@code shop-spi-ai}）的类型，失败一律抛 {@link SpiException}（与接入包同一套分类），
 * 网关据此记 FAILED 并抛 {@code AGT_AI_UNAVAILABLE}。不要在事务里调用。
 */
public interface AiChannelApi {

    /** 绑定与连接里的提供方 code。 */
    String PROVIDER = "octopus";

    /** 该身份（沿身份链合并后）的 AI 绑定走 Octopus 时，返回连接 id；否则为空。 */
    Optional<String> boundConnection(String identity);

    CompletionResult complete(String connectionId, CompletionRequest request, CallMeta meta);

    /** 返回 Octopus（上游）的批次 id。 */
    String submitBatch(String connectionId, List<BatchItem> items, CallMeta meta);

    BatchStatus pollBatch(String connectionId, String batchId);

    /** 批次结束后可重复取。 */
    List<BatchItemResult> batchResults(String connectionId, String batchId);

    /** 只用于 Octopus 侧统计（不含提示词与变量）。 */
    record CallMeta(String bizCode, String role, String skill, String promptRef) {}
}
