package com.yuanyuan.spi.tck.trend;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.TestInstance;

/**
 * 热度来源接入包的 TCK（平台 SPI 计划 X1）：{@link PackageTck} 的产物检查 + {@link TrendSourceBehaviorTck} 的行为用例。包的
 * {@code *TckTest} 继承本类，实现 {@link #simulate}、{@link #trendContext} 等（录制服务器可用 {@code tax.TaxStubServer}）。
 *
 * <p>平台默认提供方（不是包、没有产物）不继承本类，直接实现 {@link TrendSourceBehaviorTck}。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class TrendSourceProviderTck extends PackageTck implements TrendSourceBehaviorTck {

    /** 热度来源契约的能力 → 端口。 */
    public static final ContractSpec<TrendSourceProvider> SPEC = ContractSpec.of(TrendSourceProvider.class)
            .port("discover", TrendSourceProvider::discover, SourceCapability.DISCOVER.name())
            .port("verify", TrendSourceProvider::verify, SourceCapability.VERIFY.name())
            .port("series", TrendSourceProvider::series, SourceCapability.TIME_SERIES.name())
            .port("inbound", TrendSourceProvider::inbound, SourceCapability.INBOUND.name())
            .capability(SourceCapability.PRODUCT_HINTS.name())
            .build();

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    /** 包里登记的唯一热度来源提供方。 */
    @Override
    public TrendSourceProvider trendProvider() {
        List<TrendSourceProvider> found = packageUnderTest().providers().stream()
                .filter(TrendSourceProvider.class::isInstance)
                .map(TrendSourceProvider.class::cast)
                .toList();
        assertThat(found).as("trend source providers registered in the package").hasSize(1);
        return found.getFirst();
    }

    /** 造上下文（凭证、连接参数、预算）。 */
    public static CallContext callContext(
            Map<String, String> credentials, Map<String, String> settings, CallBudget budget) {
        Clock clock = Clock.systemUTC();
        Map<String, String> creds = Map.copyOf(credentials);
        return new CallContext(
                BizContext.of("vsmall.2c"),
                new ConnectionRef("tck", "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(creds.get(name)).filter(v -> !v.isBlank()),
                new TckCallContexts.MapTokenCache(),
                budget,
                settings,
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }
}
