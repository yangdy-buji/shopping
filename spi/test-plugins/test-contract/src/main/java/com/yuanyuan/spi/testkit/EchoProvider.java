package com.yuanyuan.spi.testkit;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiOperation;

/** 测试契约：运行时隔离用例（依赖冲突、超时、熔断、类加载器、MDC）。 */
@SpiContract(capability = "test-echo", version = "1.0")
public interface EchoProvider extends CapabilityProvider {

    /** 包里那份第三方库（java-semver）所在 jar 的文件名，用来看各包用的是不是自己的版本。 */
    String libraryVersion(CallContext ctx);

    /** 睡眠给定毫秒后返回；声明了 200 毫秒超时。 */
    @SpiOperation(timeoutMs = 200)
    String sleep(CallContext ctx, long millis);

    /** 经熔断的操作：text 为 {@code fail} 时抛可重试错误。 */
    @SpiOperation(breaker = true)
    String echo(CallContext ctx, String text);

    /** 调用期间的线程上下文类加载器是不是包自己的、MDC 里的业务身份、上下文里的连接。 */
    String probe(CallContext ctx);
}
