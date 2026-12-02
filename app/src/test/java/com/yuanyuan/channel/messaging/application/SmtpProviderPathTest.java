package com.yuanyuan.channel.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.util.FileSystemUtils;

/**
 * SMTP 供应商的失败结果（变更 iteration-5 #302）：迁移前 channel-messaging {@code SmtpFailuresTest} 末尾 4 个「供应商」用例，断言的是平台类型
 * （{@code BizException}、{@code ChannelTemporaryException}、回执），平台 SPI 计划 M1 后由「平台门面 {@link MessagingSpiAdapter} + 真实运行时 + 从 zip
 * 加载的 messaging-smtp 包 + 真实 JavaMail」共同给出，所以搬到 app（只有 app 同时有运行时与包目录）。
 *
 * <p>只改构造方式：迁移前 {@code provider(failure)} 用抛出给定异常的 {@code JavaMailSender} 替身，这里换成按脚本回码的 SMTP 服务器（{@link RecordingSmtp}，
 * 设了线程池），失败用同样的返回码。断言除 {@link #providerReturnsAReceiptWhenOnlyTheCloseFailed()} 一处外逐字不变（那一处见方法说明，
 * platform-spi #866，已报总控）。分类本身（含关连接失败）由包内 {@code SmtpFailuresTest} 原样覆盖。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SmtpProviderPathTest {

    static final String ADDRESS = "secret.person@example.com";

    /** 迁移前的失败异常在这里是「服务器怎么回」。 */
    interface Script extends Consumer<RecordingSmtp> {}

    RecordingSmtp smtp;
    AnnotationConfigApplicationContext ctx;
    Path work;

    @BeforeAll
    void start() throws IOException {
        smtp = new RecordingSmtp();
        work = Files.createTempDirectory("m1-smtp-path");
        ctx = new AnnotationConfigApplicationContext();
        TestPropertyValues.of(
                        "shop.spi.plugins-dir="
                                + Path.of("target/payment-plugins").toAbsolutePath(),
                        "shop.spi.work-dir=" + work.resolve("work"),
                        "shop.biz.identities[vsmall.2c].capabilities.messaging.providers[0]=smtp",
                        "shop.biz.identities[vsmall.2c].capabilities.messaging.settings.smtp.connection=smtp-main",
                        "shop.biz.connections.smtp-main.provider=smtp",
                        "shop.biz.connections.smtp-main.credentials.password=env:M1_TEST_SMTP_PASSWORD",
                        "shop.biz.connections.smtp-main.settings.host=127.0.0.1",
                        "shop.biz.connections.smtp-main.settings.port=" + smtp.port,
                        "shop.biz.connections.smtp-main.settings.connect-timeout-ms=1000",
                        "shop.biz.connections.smtp-main.settings.read-timeout-ms=2000",
                        "shop.biz.connections.smtp-main.settings.write-timeout-ms=2000",
                        "shop.biz.connections.smtp-main.settings.from=Shop <system@x.test>",
                        "shop.biz.default-connections.messaging.smtp=smtp-main")
                .applyTo(ctx);
        ctx.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
        ctx.register(SpiRuntimeConfiguration.class);
        ctx.refresh();
    }

    @AfterAll
    void stop() throws IOException {
        ctx.close();
        smtp.close();
        // 包解压目录约 96M，不删会在系统临时目录里越积越多
        FileSystemUtils.deleteRecursively(work);
    }

    @BeforeEach
    void reset() {
        smtp.rcptTo = 250;
        smtp.dataEnd = 250;
        smtp.dropAfterData = false;
        smtp.accepted.clear();
    }

    static Script rcpt(int code) {
        return s -> s.rcptTo = code;
    }

    static Script data(int code) {
        return s -> s.dataEnd = code;
    }

    /** 平台侧 smtp 供应商（门面）：经运行时调用包，服务器按脚本应答。 */
    ChannelProvider provider(Script failure) {
        failure.accept(smtp);
        return new MessagingSpiAdapter(ctx.getBean(SpiInvoker.class), MessageChannel.EMAIL, "smtp", "vsmall.2c");
    }

    @Test
    void providerThrowsBizExceptionOnPermanentFailure() throws Exception {
        Script failure = rcpt(550);
        assertThatThrownBy(() -> provider(failure).send(OutboundMessage.email(ADDRESS, "s", "b")))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_REJECTED.code());
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void providerThrowsTemporaryWithoutTheAddressOrTheCause() {
        Script failure = data(454);
        assertThatThrownBy(() -> provider(failure).send(OutboundMessage.email(ADDRESS, "s", "b")))
                .isInstanceOfSatisfying(ChannelTemporaryException.class, e -> {
                    assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_UNAVAILABLE.code());
                    assertThat(e.getMessage()).contains("returnCode=454").doesNotContain("example.com");
                    assertThat(e.getCause()).isNull();
                });
    }

    /**
     * 迁移前断言 {@code .isEqualTo(SmtpEmailProvider.CODE)}：平台类 {@code SmtpEmailProvider} 已搬进包（平台不能引用包里的类），这里写它的值
     * {@code "smtp"}（同一含义：回执的 provider 是 smtp 供应商的标识）。另：端到端无法稳定让 JavaMail 关连接时抛异常（服务器在 DATA 之后断开时，
     * QUIT 读到 EOF 不报错），这里只证明「邮件被接受后连接异常断开仍返回回执」；「关连接失败算已发出」的分类由包内 SmtpFailuresTest 覆盖。
     */
    @Test
    void providerReturnsAReceiptWhenOnlyTheCloseFailed() {
        Script failure = s -> s.dropAfterData = true;
        assertThat(provider(failure)
                        .send(OutboundMessage.email(ADDRESS, "s", "b"))
                        .provider())
                .isEqualTo("smtp");
    }

    @Test
    void malformedRecipientIsRejectedWithoutReachingTheServer() {
        Script unused = s -> {};
        assertThatThrownBy(() -> provider(unused).send(OutboundMessage.email("not an address", "s", "b")))
                .isInstanceOf(BizException.class);
    }
}
