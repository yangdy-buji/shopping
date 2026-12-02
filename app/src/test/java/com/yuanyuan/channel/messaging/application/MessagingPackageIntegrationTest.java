package com.yuanyuan.channel.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 消息接入包（平台 SPI 计划 M1，platform-spi #865–#867）：messaging-smtp 从正式产物 zip（{@code target/payment-plugins}）加载，经运行时、平台门面与
 * 路由发出真实的 JavaMail 邮件；SMTP 失败分类经整条路径不变；平台 classpath 上没有 JavaMail。
 */
class MessagingPackageIntegrationTest {

    static final String ADDRESS = "private.buyer@example.test";

    @TempDir
    Path tmp;

    RecordingSmtp smtp;

    @BeforeEach
    void start() {
        smtp = new RecordingSmtp();
    }

    @AfterEach
    void stop() {
        smtp.close();
    }

    ApplicationContextRunner runtime(String... extra) {
        List<String> props = new ArrayList<>(List.of(
                "shop.spi.plugins-dir=" + Path.of("target/payment-plugins").toAbsolutePath(),
                "shop.spi.work-dir=" + tmp.resolve("work"),
                "shop.biz.identities[vsmall.2c].capabilities.messaging.providers[0]=smtp",
                "shop.biz.identities[vsmall.2c].capabilities.messaging.settings.smtp.connection=smtp-main",
                "shop.biz.connections.smtp-main.provider=smtp",
                "shop.biz.connections.smtp-main.credentials.password=env:M1_TEST_SMTP_PASSWORD",
                "shop.biz.connections.smtp-main.settings.host=127.0.0.1",
                "shop.biz.connections.smtp-main.settings.port=" + smtp.port,
                "shop.biz.connections.smtp-main.settings.connect-timeout-ms=1000",
                "shop.biz.connections.smtp-main.settings.read-timeout-ms=2000",
                "shop.biz.connections.smtp-main.settings.write-timeout-ms=2000",
                "shop.biz.connections.smtp-main.settings.from=VS Mall <no-reply@yuanyuan.local>",
                "shop.biz.connections.smtp-main.settings.marketing-from=VS Mall Deals <deals@news.yuanyuan.local>",
                "shop.biz.default-connections.messaging.smtp=smtp-main",
                "shop.messaging.routes.email=smtp",
                "M1_TEST_SMTP_PASSWORD=test-only-password"));
        props.addAll(List.of(extra));
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withUserConfiguration(MessagingConfiguration.class)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(props.toArray(String[]::new));
    }

    static OutboundMessage promotionalHtml() {
        return new OutboundMessage(
                MessageChannel.EMAIL,
                "Private Buyer <" + ADDRESS + ">",
                "Deals — this week",
                "plain body",
                "<p>html body</p>",
                Map.of(
                        "List-Unsubscribe",
                        "<https://www.vsmall.cc/u?token=t1>",
                        "List-Unsubscribe-Post",
                        "List-Unsubscribe=One-Click"),
                true);
    }

    @Test
    void packageIsLoadedFromItsZipAndJavaMailIsNotOnThePlatform() {
        runtime().run(ctx -> {
            assertThat(ctx.getBean(SpiInvoker.class).packages())
                    .filteredOn(p -> p.code().equals("messaging-smtp"))
                    .singleElement()
                    .satisfies(p -> {
                        assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                        assertThat(p.critical()).isFalse();
                        assertThat(p.providers()).anyMatch(s -> s.endsWith("smtp"));
                    });
            assertThat(ctx.getBean(MessageDispatcher.class).routeOf(MessageChannel.EMAIL))
                    .contains("smtp");
        });
        // JavaMail 只在包的 lib/ 里：平台（与测试）类加载器上没有
        for (String name : List.of("jakarta.mail.Session", "org.eclipse.angus.mail.smtp.SMTPTransport")) {
            assertThatThrownBy(() -> Class.forName(name, false, getClass().getClassLoader()))
                    .as(name)
                    .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void htmlMarketingMailGoesThroughTheDispatcherAndThePackage() {
        runtime().run(ctx -> {
            SendReceipt r = ctx.getBean(MessageDispatcher.class).dispatch(promotionalHtml());
            assertThat(r.provider()).isEqualTo("smtp");
            assertThat(r.channel()).isEqualTo(MessageChannel.EMAIL);
            assertThat(r.providerMessageId()).endsWith("@yuanyuan>");
            assertThat(smtp.accepted).hasSize(1);
            String data = String.join("\n", smtp.accepted.getFirst());
            assertThat(data)
                    .contains("Message-ID: " + r.providerMessageId())
                    .contains("From: VS Mall Deals <deals@news.yuanyuan.local>")
                    .contains("List-Unsubscribe: <https://www.vsmall.cc/u?token=t1>")
                    .contains("List-Unsubscribe-Post: List-Unsubscribe=One-Click")
                    .contains("multipart/mixed")
                    .contains("multipart/related")
                    .contains("multipart/alternative")
                    .contains("Content-Type: text/html;charset=UTF-8")
                    .contains("html body");
            MeterRegistry meters = ctx.getBean(MeterRegistry.class);
            assertThat(meters.get("shop_messaging_send")
                            .tags("channel", "email", "provider", "smtp", "outcome", "sent")
                            .counter()
                            .count())
                    .isEqualTo(1.0);
        });
    }

    @Test
    void smtpFailuresKeepTheirClassificationThroughThePackage() {
        runtime().run(ctx -> {
            MessageDispatcher d = ctx.getBean(MessageDispatcher.class);
            smtp.rcptTo = 550;
            assertThatThrownBy(() -> d.dispatch(promotionalHtml())).isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_REJECTED.code());
                assertThat(e.getCause()).isNull();
            });
            smtp.rcptTo = 451;
            assertThatThrownBy(() -> d.dispatch(promotionalHtml()))
                    .isInstanceOfSatisfying(ChannelTemporaryException.class, e -> {
                        assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_UNAVAILABLE.code());
                        assertThat(e.getMessage()).contains("RETRYABLE").contains("returnCode=451");
                        assertThat(e.getMessage())
                                .doesNotContain("private.buyer")
                                .doesNotContain("example.test");
                        assertThat(e.getCause()).isNull();
                    });
            smtp.rcptTo = 250;
            smtp.stop();
            assertThatThrownBy(() -> d.dispatch(promotionalHtml()))
                    .isInstanceOfSatisfying(
                            ChannelTemporaryException.class,
                            e -> assertThat(e.getMessage())
                                    .contains("RETRYABLE")
                                    .doesNotContain("private.buyer"));
            smtp.start();
            assertThat(d.dispatch(promotionalHtml()).provider()).isEqualTo("smtp");
            MeterRegistry meters = ctx.getBean(MeterRegistry.class);
            assertThat(meters.get("shop_messaging_send")
                            .tags("provider", "smtp", "outcome", "rejected")
                            .counter()
                            .count())
                    .isEqualTo(1.0);
            assertThat(meters.get("shop_messaging_send")
                            .tags("provider", "smtp", "outcome", "error")
                            .counter()
                            .count())
                    .isEqualTo(2.0);
        });
    }

    @Test
    void authenticationFailureIsTemporary() {
        smtp.requireAuth = true;
        runtime(
                        "shop.biz.connections.smtp-main.settings.auth=true",
                        "shop.biz.connections.smtp-main.settings.username=ses-user")
                .run(ctx -> assertThatThrownBy(
                                () -> ctx.getBean(MessageDispatcher.class).dispatch(promotionalHtml()))
                        .isInstanceOfSatisfying(
                                ChannelTemporaryException.class,
                                e -> assertThat(e.getMessage()).contains("AUTH_FAILED")));
        assertThat(smtp.accepted).isEmpty();
    }

    @Test
    void aRouteThatIsNeitherABeanNorBoundFailsStartup() {
        runtime("shop.messaging.routes.email=ses")
                .run(ctx -> assertThat(ctx.getStartupFailure())
                        .rootCause()
                        .hasMessageContaining("shop.messaging.routes.email=ses")
                        .hasMessageContaining("capabilities.messaging.providers"));
    }

    // ---------- 按业务身份选连接（b2b-#20） ----------

    static final String B2B = "self.voyageseek.2b";

    ApplicationContextRunner withB2b(String... extra) {
        List<String> props = new ArrayList<>(List.of(
                "shop.biz.identities[self.voyageseek.2b].capabilities.messaging.providers[0]=smtp",
                "shop.biz.identities[self.voyageseek.2b].capabilities.messaging.settings.smtp.connection=smtp-b2b",
                "shop.biz.connections.smtp-b2b.provider=smtp",
                "shop.biz.connections.smtp-b2b.settings.host=127.0.0.1",
                "shop.biz.connections.smtp-b2b.settings.port=" + smtp.port,
                "shop.biz.connections.smtp-b2b.settings.from=VoyageSeek <no-reply@voyageseek.test>"));
        props.addAll(List.of(extra));
        return runtime(props.toArray(String[]::new));
    }

    static OutboundMessage mail(String identity, Map<String, String> headers) {
        return new OutboundMessage(MessageChannel.EMAIL, ADDRESS, "s", "b", null, headers, false, identity);
    }

    @Test
    void twoIdentitiesInOneProcessSendFromTheirOwnAddress() {
        withB2b().run(ctx -> {
            MessageDispatcher d = ctx.getBean(MessageDispatcher.class);
            d.dispatch(mail(null, Map.of()));
            d.dispatch(mail(B2B, Map.of("Reply-To", "partners@voyageseek.test")));
            d.dispatch(mail("self.vsmall.2c", Map.of()));
            assertThat(smtp.accepted).hasSize(3);
            assertThat(smtp.accepted.get(0))
                    .contains("From: VS Mall <no-reply@yuanyuan.local>")
                    .noneMatch(l -> l.startsWith("Reply-To:"));
            assertThat(smtp.accepted.get(1))
                    .contains("From: VoyageSeek <no-reply@voyageseek.test>")
                    .contains("Reply-To: partners@voyageseek.test");
            // 子身份沿链继承零售的连接
            assertThat(smtp.accepted.get(2)).contains("From: VS Mall <no-reply@yuanyuan.local>");
        });
    }

    /** 没有绑定消息能力、绑定了但没写连接、连接没有发件人、编码不合法的身份：终态失败，不能落到默认连接用零售的发件人发出去。 */
    @Test
    void anIdentityWithoutItsOwnConnectionNeverFallsBackToTheRetailSender() {
        withB2b(
                        "shop.biz.identities[half.2d].capabilities.messaging.providers[0]=smtp",
                        "shop.biz.identities[blank.2d].capabilities.messaging.providers[0]=smtp",
                        "shop.biz.identities[blank.2d].capabilities.messaging.settings.smtp.connection=smtp-blank",
                        "shop.biz.connections.smtp-blank.provider=smtp",
                        "shop.biz.connections.smtp-blank.settings.host=127.0.0.1",
                        "shop.biz.connections.smtp-blank.settings.port=" + smtp.port,
                        "shop.biz.connections.smtp-blank.settings.from= ")
                .run(ctx -> {
                    MessageDispatcher d = ctx.getBean(MessageDispatcher.class);
                    for (String identity : List.of("voyageseek.2b", "half.2d", "blank.2d", "nowhere", "Not A Code")) {
                        assertThatThrownBy(() -> d.dispatch(mail(identity, Map.of())))
                                .as(identity)
                                .isInstanceOfSatisfying(
                                        BizException.class,
                                        e -> assertThat(e.code())
                                                .isEqualTo(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER.code()));
                    }
                    assertThat(smtp.accepted).isEmpty();
                });
    }

    @Test
    void aTestDoubleBeanStillWinsForItsOwnRoute() {
        List<OutboundMessage> captured = new ArrayList<>();
        ChannelProvider capture = new ChannelProvider() {
            @Override
            public MessageChannel channel() {
                return MessageChannel.EMAIL;
            }

            @Override
            public String code() {
                return "capture";
            }

            @Override
            public Capabilities capabilities() {
                return new Capabilities(true, true);
            }

            @Override
            public SendReceipt send(OutboundMessage message) {
                captured.add(message);
                return new SendReceipt(MessageChannel.EMAIL, "test", "<1@test>");
            }
        };
        runtime("shop.messaging.routes.email=capture")
                .withBean(ChannelProvider.class, () -> capture)
                .run(ctx -> {
                    MessageDispatcher d = ctx.getBean(MessageDispatcher.class);
                    assertThat(d.routeOf(MessageChannel.EMAIL)).contains("capture");
                    d.dispatch(promotionalHtml());
                    assertThat(captured).hasSize(1);
                    assertThat(smtp.accepted).isEmpty();
                });
    }
}
