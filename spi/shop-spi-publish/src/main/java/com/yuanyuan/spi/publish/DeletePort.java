package com.yuanyuan.spi.publish;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 删帖端口（能力 DELETE；回滚句柄「发布后 = 平台删除帖子」）。平台不允许删除时抛 UNSUPPORTED，由人工处理。已删除视为成功。 */
public interface DeletePort {

    @SpiOperation(timeoutMs = PublishTimeouts.READ_MS)
    void delete(CallContext ctx, ExternalPostRef ref);
}
