package com.yuanyuan.spi.tck.publish;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.publish.PublishCapability;
import com.yuanyuan.spi.publish.PublisherProvider;
import com.yuanyuan.spi.tck.ContractSpec;
import com.yuanyuan.spi.tck.PackageTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.TestInstance;

/**
 * 社媒发布接入包的 TCK（平台 SPI 计划 G3）：{@link PackageTck} 的产物检查 + {@link PublisherBehaviorTck} 的行为用例。包的 {@code *TckTest}
 * 继承本类，实现 {@link #simulate}、{@link #publishContext} 等（录制服务器可用 {@code tax.TaxStubServer}）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class PublisherProviderTck extends PackageTck implements PublisherBehaviorTck {

    /** 发布契约的能力 → 端口。 */
    public static final ContractSpec<PublisherProvider> SPEC = ContractSpec.of(PublisherProvider.class)
            .port("metrics", PublisherProvider::metrics, PublishCapability.METRICS.name())
            .port("delete", PublisherProvider::delete, PublishCapability.DELETE.name())
            .port("accountLink", PublisherProvider::accountLink, PublishCapability.ACCOUNT_LINK.name())
            .capability(
                    PublishCapability.NATIVE_SCHEDULING.name(),
                    PublishCapability.DRAFT_TO_INBOX.name(),
                    PublishCapability.MULTI_PLATFORM.name())
            .build();

    @Override
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of(SPEC);
    }

    /** 包里登记的唯一发布提供方。 */
    @Override
    public PublisherProvider publisher() {
        List<PublisherProvider> found = packageUnderTest().providers().stream()
                .filter(PublisherProvider.class::isInstance)
                .map(PublisherProvider.class::cast)
                .toList();
        assertThat(found).as("publisher providers registered in the package").hasSize(1);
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
