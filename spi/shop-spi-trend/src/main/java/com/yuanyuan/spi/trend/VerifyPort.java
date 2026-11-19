package com.yuanyuan.spi.trend;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 验证已知关键词（{@link SourceCapability#VERIFY}）。 */
public interface VerifyPort {

    @SpiOperation(breaker = true, timeoutMs = TrendTimeouts.FETCH_MS)
    List<TrendSignal> verify(CallContext ctx, VerifyQuery query);
}
