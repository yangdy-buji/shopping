package com.yuanyuan.spi.trend;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 推送 / 导入（{@link SourceCapability#INBOUND}）：只解析，不访问外部；同一载荷两次结果相同。 */
public interface InboundPort {

    @SpiOperation(timeoutMs = TrendTimeouts.LOCAL_MS)
    List<TrendSignal> parse(CallContext ctx, InboundPayload payload);
}
