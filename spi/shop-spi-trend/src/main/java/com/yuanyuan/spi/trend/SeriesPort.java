package com.yuanyuan.spi.trend;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 时间序列（{@link SourceCapability#TIME_SERIES}）。 */
public interface SeriesPort {

    @SpiOperation(breaker = true, timeoutMs = TrendTimeouts.FETCH_MS)
    TimeSeries series(CallContext ctx, String keyword, String region, Window window);
}
