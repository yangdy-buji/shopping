package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiOperation;

/** 运行时单测用的契约（在共享白名单 com.yuanyuan.spi 下）。 */
@SpiContract(capability = "ping", version = "1.2")
public interface PingProvider extends CapabilityProvider {

    String ping(CallContext ctx, String text);

    @SpiOperation(breaker = true, timeoutMs = 150)
    String charge(CallContext ctx, String text);

    /** 端口：调用经端口方法时按端口方法的声明处理。 */
    PingPort port();

    interface PingPort {
        @SpiOperation(breaker = true, breakerGroup = "port")
        String send(CallContext ctx, String text);

        String query(String id);
    }
}
