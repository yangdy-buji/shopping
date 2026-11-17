package com.yuanyuan.testplugin.alpha;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.testkit.EchoProvider;
import java.time.Instant;
import java.util.Set;
import org.slf4j.MDC;

/** 测试提供方 alpha。 */
public final class AlphaEchoProvider implements EchoProvider {

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor("alpha", "test provider alpha", "1.0", Set.of());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return new HealthStatus(HealthStatus.State.UP, "ok", Instant.now());
    }

    @Override
    public String libraryVersion(CallContext ctx) {
        return java.nio.file.Path.of(com.github.zafarkhaja.semver.Version.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .getPath())
                .getFileName()
                .toString();
    }

    @Override
    public String sleep(CallContext ctx, long millis) {
        return "slept:" + millis;
    }

    @Override
    public String echo(CallContext ctx, String text) {
        if ("fail".equals(text)) {
            throw SpiException.retryable("upstream 503");
        }
        return "alpha:" + text;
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
