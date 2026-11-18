package com.yuanyuan.spi.ai;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/**
 * 批量端口（Claude Message Batches 一类：异步处理，按条计费通常为同步价的一半）。提交后平台定时轮询，结束后取结果。
 *
 * <p>结果按 {@link BatchItem#customId()} 对应，<b>不按顺序</b>：提供方可以任意顺序返回。
 */
public interface BatchPort {

    /**
     * 提交一批请求。
     *
     * @return 提供方的批次 id
     */
    @SpiOperation(breaker = true, timeoutMs = AiTimeouts.BATCH_MS)
    String submit(CallContext ctx, List<BatchItem> items);

    /** 查询批次状态（不经熔断：已提交的批次必须能查到）。 */
    @SpiOperation(timeoutMs = AiTimeouts.BATCH_MS)
    BatchStatus poll(CallContext ctx, String batchId);

    /** 取已结束批次的全部结果（未结束时抛 {@code INVALID_REQUEST}）。 */
    @SpiOperation(timeoutMs = AiTimeouts.BATCH_MS)
    List<BatchItemResult> results(CallContext ctx, String batchId);
}
