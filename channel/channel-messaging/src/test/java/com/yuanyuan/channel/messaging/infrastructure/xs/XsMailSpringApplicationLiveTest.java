package com.yuanyuan.channel.messaging.infrastructure.xs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.common.BizException;
import com.yuanyuan.pandora.boot.autoconfigure.PandoraAutoConfiguration;
import com.yuanyuan.pandora.boot.autoconfigure.rpc.RpcAutoConfiguration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * 走 {@code SpringApplication} 的真实接线（默认跳过，变更 b2b-#40 评审 L7）：与 {@link XsPandoraWiringLiveTest} 相同的探测（xs 必拒的请求，不发信），
 * 但经完整的 Spring Boot 启动流程——{@code spring.factories} 里的 EnvironmentPostProcessor（Starter 的 ProfileEnvironmentPostProcessor、本模块的
 * {@link PandoraSarGuard}）都会执行。显式设了 profile，断言 Starter 没有再加 profile。
 *
 * <pre>{@code
 * XS_PANDORA_WIRING=1 PANDORA_SAR_PATH=<解压后的 SAR 绝对路径> ./mvnw -pl channel/channel-messaging test -Dtest=XsMailSpringApplicationLiveTest
 * }</pre>
 *
 * <p>两个 live 用例分开跑（{@code -Dtest=} 只给一个）：SAR 的共享类加载器按进程只能认领一次（{@code shared.classloader.lifetime=process}），
 * 同一 JVM 里第二次加载 Pandora 会失败（A process shared realm has already been claimed）。
 */
@EnabledIfEnvironmentVariable(named = "XS_PANDORA_WIRING", matches = "1")
class XsMailSpringApplicationLiveTest {

    @SpringBootConfiguration
    @ImportAutoConfiguration({PandoraAutoConfiguration.class, RpcAutoConfiguration.class})
    @Import(XsEmailClient.class)
    static class ProbeApp {}

    @Test
    void theFullBootSequenceWiresTheClientAndXsAnswers() {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ProbeApp.class)
                .web(WebApplicationType.NONE)
                .profiles("live")
                .properties(
                        "pandora.enabled=true",
                        "pandora.sar-path=" + System.getenv("PANDORA_SAR_PATH"),
                        "pandora.include-plugins[0]=plugin-light-rpc",
                        "pandora.rpc.enabled=true",
                        "pandora.rpc.provider-enabled=false",
                        "pandora.rpc.consumer-enabled=true")
                .run()) {
            assertThat(ctx.getEnvironment().getActiveProfiles()).containsExactly("live");
            assertThat(ctx.getEnvironment().getProperty("pandora.enabled")).isEqualTo("true");
            XsEmailClient client = ctx.getBean(XsEmailClient.class);
            assertThat(client.wired()).isTrue();
            BizException e = catchThrowableOfType(
                    BizException.class,
                    () -> client.send(
                            new OutboundMessage(
                                    MessageChannel.EMAIL,
                                    "not-an-address",
                                    "wiring probe",
                                    "never sent",
                                    null,
                                    Map.of(),
                                    false,
                                    "self.voyageseek.2b",
                                    "MPROBE2"),
                            Map.of("from", "VoyageSeek <noreply@voyageseekllc.com>"),
                            "self.voyageseek.2b"));
            assertThat(e).as("xs answered INVALID_ARGUMENT").isNotNull();
            assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_REJECTED.code());
        }
    }
}
