package com.yuanyuan.testplugin.slow;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.testkit.EchoProvider;
import java.time.Instant;
import java.util.Set;
import org.slf4j.MDC;

/** 测试提供方 slow。 */
public final class SlowEchoProvider implements EchoProvider {

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor("slow", "test provider slow", "1.0", Set.of());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return new HealthStatus(HealthStatus.State.UP, "ok", Instant.now());
    }

    @Override
    public String libraryVersion(CallContext ctx) {
        return "none";
    }

    @Override
    public String sleep(CallContext ctx, long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
        return "slept:" + millis;
    }

    @Override
    public String echo(CallContext ctx, String text) {
        if ("fail".equals(text)) {
            throw SpiException.retryable("upstream 503");
        }
        return "slow:" + text;
    }

    @Override
    public String probe(CallContext ctx) {
        boolean own =
                Thread.currentThread().getContextClassLoader() == getClass().getClassLoader();
        return "tccl=" + (own ? "own" : "other")
                + ";bizCode=" + MDC.get("bizCode")
                + ";biz=" + ctx.biz().identity().code()
                + ";connection=" + ctx.connection().connectionId()
                + ";credential="
                + ctx.credentials().get("api-key").map(v -> "present").orElse("absent")
                + ";setting=" + ctx.setting("statementDescriptor").orElse("-");
    }
}
