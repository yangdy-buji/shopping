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
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Pandora Starter 在本应用的 Spring Boot 版本下的接线（默认跳过，变更 b2b-#40）：真的加载 SAR、连 Nacos，Starter 给 {@link XsEmailClient} 注入代理，
 * 再发一个 xs 必定拒绝的请求（收件人不是邮件地址 → {@code INVALID_ARGUMENT}），证明 RPC 往返通了，**不会发出任何邮件**。
 *
 * <pre>{@code
 * XS_PANDORA_WIRING=1 PANDORA_SAR_PATH=<解压后的 SAR 绝对路径> ./mvnw -pl channel/channel-messaging test -Dtest=XsPandoraWiringLiveTest
 * }</pre>
 *
 * <p>两个 live 用例分开跑（{@code -Dtest=} 只给一个）：SAR 的共享类加载器按进程只能认领一次（{@code shared.classloader.lifetime=process}），
 * 同一 JVM 里第二次加载 Pandora 会失败（A process shared realm has already been claimed）。
 *
 * Nacos 凭证与命名空间用运行目录或用户目录的 {@code .credentials}（{@code [nacos]} 组，xs 注册在哪个命名空间就写哪个）。
 */
@EnabledIfEnvironmentVariable(named = "XS_PANDORA_WIRING", matches = "1")
class XsPandoraWiringLiveTest {

    @Test
    void theStarterInjectsTheProxyAndXsAnswers() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PandoraAutoConfiguration.class, RpcAutoConfiguration.class))
                .withBean(XsEmailClient.class)
                .withPropertyValues(
                        "pandora.enabled=true",
                        "pandora.sar-path=" + System.getenv("PANDORA_SAR_PATH"),
                        "pandora.include-plugins[0]=plugin-light-rpc",
                        "pandora.rpc.enabled=true",
                        "pandora.rpc.provider-enabled=false",
                        "pandora.rpc.consumer-enabled=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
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
                                            "MPROBE"),
                                    Map.of("from", "VoyageSeek <noreply@voyageseekllc.com>"),
                                    "self.voyageseek.2b"));
                    assertThat(e).as("xs answered INVALID_ARGUMENT").isNotNull();
                    assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_REJECTED.code());
                });
    }
}
