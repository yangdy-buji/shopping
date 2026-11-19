package com.yuanyuan.spi.trend;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/** 发现新热点（{@link SourceCapability#DISCOVER}）；平台分页到游标为空或预算用完。 */
public interface DiscoverPort {

    @SpiOperation(breaker = true, timeoutMs = TrendTimeouts.FETCH_MS)
    Page<TrendSignal> discover(CallContext ctx, DiscoverQuery query, Optional<String> cursor);
}
