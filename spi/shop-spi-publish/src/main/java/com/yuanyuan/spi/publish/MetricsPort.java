package com.yuanyuan.spi.publish;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/** 指标端口（能力 METRICS）。 */
public interface MetricsPort {

    /** 平台还没有数据或帖子已不存在时为空。 */
    @SpiOperation(timeoutMs = PublishTimeouts.READ_MS)
    Optional<PostMetrics> metrics(CallContext ctx, ExternalPostRef ref);
}
