package com.yuanyuan.channel.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.channel.messaging.infrastructure.xs.XsEmailClient;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailMessage;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.xs.notification.EmailNotificationPort;
import com.yuanyuan.xs.notification.EmailNotificationRequest;
import com.yuanyuan.xs.notification.EmailNotificationResult;
import com.yuanyuan.xs.notification.R;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * B2B 发信连接的选择与校验（b2b-#20），用正式的 application.yml：零售与 B2B 各一台要鉴权的 SMTP。漏配 B2B_MAIL_* 时启动失败，
 * 绕过校验直接用独立连接也不会把零售的账号或口令发给 B2B 的主机。
 */
class B2bMailConnectionTest {

    static final String B2B = "self.voyageseek.2b";
    static final String RETAIL_USER = "retail-user";
    static final String RETAIL_PASSWORD = "retail-" + "x".repeat(8);
    static final String B2B_USER = "b2b-user";
    static final String B2B_PASSWORD = "b2b-" + "y".repeat(8);

    @TempDir
    Path tmp;

    RecordingSmtp retail;
    RecordingSmtp dedicated;

    @BeforeEach
    void start() {
        retail = new RecordingSmtp();
        dedicated = new RecordingSmtp();
        retail.requireAuth = true;
        dedicated.requireAuth = true;
        // 走完鉴权，口令真的会发出来：否则「没收到零售口令」的断言是空的
        retail.acceptAuth = true;
        dedicated.acceptAuth = true;
    }

    @AfterEach
    void stop() {
        retail.close();
        dedicated.close();
    }

    ApplicationContextRunner base(String... extra) {
        List<String> props = new ArrayList<>(List.of(
                "spring.profiles.active=test",
                "shop.spi.plugins-dir=" + Path.of("target/payment-plugins").toAbsolutePath(),
                "shop.spi.work-dir=" + tmp.resolve("work"),
                "MAIL_HOST=127.0.0.1",
                "MAIL_PORT=" + retail.port,
                "MAIL_USERNAME=" + RETAIL_USER,
                "MAIL_PASSWORD=" + RETAIL_PASSWORD,
                "MAIL_SMTP_AUTH=true",
                "B2B_MAIL_PORT=" + dedicated.port,
                "B2B_MAIL_STARTTLS=false"));
        props.addAll(List.of(extra));
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withPropertyValues(props.toArray(String[]::new));
    }

    ApplicationContextRunner app(String... extra) {
        return base(extra).withUserConfiguration(MessagingConfiguration.class);
    }

    static OutboundMessage mail(String identity) {
        return new OutboundMessage(MessageChannel.EMAIL, "c@example.test", "s", "b", null, Map.of(), false, identity);
    }

    /** 客户端发来的全部命令与其中的 base64 还原（AUTH PLAIN / LOGIN 的账号与口令）。 */
    static String received(RecordingSmtp smtp) {
        StringBuilder all = new StringBuilder();
        for (String line : smtp.commands) {
            all.append(line).append('\n');
            for (String part : line.split(" ")) {
                try {
                    all.append(new String(Base64.getDecoder().decode(part), StandardCharsets.UTF_8))
                            .append('\n');
                } catch (IllegalArgumentException e) {
                    // 不是 base64
                }
            }
        }
        return all.toString();
    }

    @Test
    void byDefaultB2bSharesTheRetailServerWithItsOwnSender() {
        retail.requireAuth = false;
        app("MAIL_SMTP_AUTH=false").run(ctx -> {
            ctx.getBean(MessageDispatcher.class).dispatch(mail(B2B));
            ctx.getBean(MessageDispatcher.class).dispatch(mail(null));
            assertThat(retail.accepted.get(0)).contains("From: VoyageSeek <no-reply@voyageseekllc.com>");
            assertThat(retail.accepted.get(1)).contains("From: VS Mall <no-reply@yuanyuan.local>");
            assertThat(dedicated.commands).isEmpty();
        });
    }

    @Test
    void theDedicatedConnectionUsesOnlyItsOwnServerAndCredentials() {
        app(
                        "B2B_MAIL_CONNECTION=smtp-b2b",
                        "B2B_MAIL_HOST=127.0.0.1",
                        "B2B_MAIL_USERNAME=" + B2B_USER,
                        "B2B_MAIL_PASSWORD=" + B2B_PASSWORD)
                .run(ctx -> {
                    MessageDispatcher d = ctx.getBean(MessageDispatcher.class);
                    d.dispatch(mail(B2B));
                    assertThat(dedicated.accepted.getFirst()).contains("From: VoyageSeek <no-reply@voyageseekllc.com>");
                    assertThat(received(dedicated))
                            .contains(B2B_USER)
                            .contains(B2B_PASSWORD)
                            .doesNotContain(RETAIL_USER)
                            .doesNotContain(RETAIL_PASSWORD);
                    assertThat(retail.commands).isEmpty();
                    d.dispatch(mail(null));
                    assertThat(retail.accepted.getFirst()).contains("From: VS Mall <no-reply@yuanyuan.local>");
                    assertThat(received(retail)).contains(RETAIL_PASSWORD).doesNotContain(B2B_PASSWORD);
                });
    }

    /** 只配主机、漏配账号或口令、没配主机、连接名写错（含空串）：启动失败，两台服务器都没有被连过。 */
    @ParameterizedTest
    @CsvSource({
        "'', 127.0.0.1, '', ''",
        "smtp-b2b-shared, 127.0.0.1, b2b-user, b2b-pass",
        "smtp-b2b, 127.0.0.1, '', ''",
        "smtp-b2b, 127.0.0.1, b2b-user, ''",
        "smtp-b2b, 127.0.0.1, '', b2b-pass",
        "smtp-b2b, '', b2b-user, b2b-pass",
        "smtp-main, '', '', ''",
        "' ', '', '', ''"
    })
    void aHalfConfiguredConnectionFailsStartup(String connection, String host, String user, String password) {
        List<String> props = new ArrayList<>(
                List.of("B2B_MAIL_HOST=" + host, "B2B_MAIL_USERNAME=" + user, "B2B_MAIL_PASSWORD=" + password));
        if (!connection.isEmpty()) {
            props.add("B2B_MAIL_CONNECTION=" + connection);
        }
        app(props.toArray(String[]::new)).run(ctx -> {
            assertThat(ctx.getStartupFailure()).rootCause().hasMessageContaining("B2B_MAIL_");
            assertThat(String.valueOf(ctx.getStartupFailure())).doesNotContain(RETAIL_PASSWORD);
        });
        assertThat(dedicated.commands).isEmpty();
        assertThat(retail.commands).isEmpty();
    }

    /** 不经启动校验、直接用独立连接：缺口令就是鉴权失败，不拿零售的口令去连新主机。 */
    @ParameterizedTest
    @CsvSource({"''", "b2b-user"})
    void withoutItsPasswordTheDedicatedConnectionNeverSendsTheRetailOne(String user) {
        base("B2B_MAIL_CONNECTION=smtp-b2b", "B2B_MAIL_HOST=127.0.0.1", "B2B_MAIL_USERNAME=" + user)
                .run(ctx -> {
                    assertThatThrownBy(() -> ctx.getBean(SpiInvoker.class)
                                    .provider(MessagingProvider.class, BizContext.of(B2B))
                                    .byCode("smtp")
                                    .call((p, call) -> p.email()
                                            .orElseThrow()
                                            .send(
                                                    call,
                                                    new EmailMessage(
                                                            "c@example.test", "s", "b", null, Map.of(), false))))
                            .isInstanceOf(SpiException.class);
                    assertThat(received(dedicated)).doesNotContain(RETAIL_USER).doesNotContain(RETAIL_PASSWORD);
                    assertThat(retail.commands).isEmpty();
                });
    }

    // ---------- 经 xs 发信（b2b-#40） ----------

    /** 模拟 Pandora 已注入代理的 xs 邮件客户端（Starter 做的就是给这个字段赋值）。 */
    static XsEmailClient wiredXs(List<EmailNotificationRequest> sent) {
        XsEmailClient client = new XsEmailClient();
        EmailNotificationPort port = r -> {
            sent.add(r);
            return R.success(
                    new EmailNotificationResult(true, "EMAIL", r.getFrom(), "re_1", null, null, Instant.now()));
        };
        ReflectionTestUtils.setField(client, "port", port);
        return client;
    }

    @Test
    void theXsConnectionSendsB2bMailThroughXsAndLeavesRetailAlone() {
        retail.requireAuth = false;
        List<EmailNotificationRequest> sent = new CopyOnWriteArrayList<>();
        app("MAIL_SMTP_AUTH=false", "B2B_MAIL_CONNECTION=xs-b2b")
                .withBean(XsEmailClient.class, () -> wiredXs(sent))
                .run(ctx -> {
                    MessageDispatcher d = ctx.getBean(MessageDispatcher.class);
                    SendReceipt r = d.dispatch(new OutboundMessage(
                            MessageChannel.EMAIL, "c@example.test", "s", "b", null, Map.of(), false, B2B, "M42"));
                    assertThat(r.provider()).isEqualTo("xs-email");
                    assertThat(r.providerMessageId()).isEqualTo("re_1");
                    assertThat(sent).singleElement().satisfies(req -> {
                        assertThat(req.getFrom()).isEqualTo("noreply@voyageseekllc.com");
                        assertThat(req.getFromName()).isEqualTo("VoyageSeek");
                        assertThat(req.getAppName()).isEqualTo("shopping-b2b");
                        assertThat(req.getIdempotencyKey()).isEqualTo("shopping-b2b:M42");
                    });
                    assertThat(retail.commands).isEmpty();
                    assertThat(dedicated.commands).isEmpty();
                    d.dispatch(mail(null));
                    assertThat(retail.accepted.getFirst()).contains("From: VS Mall <no-reply@yuanyuan.local>");
                    assertThat(sent).hasSize(1);
                });
    }

    /** Pandora 没开（缺省）：照常启动，B2B 邮件记临时失败（按通知的重投再来），不落到任何 SMTP；配着 B2B_MAIL_HOST 也不算半配。 */
    @Test
    void withoutPandoraTheXsConnectionStartsAndFailsTemporarily() {
        app("B2B_MAIL_CONNECTION=xs-b2b", "B2B_MAIL_HOST=127.0.0.1")
                .withBean(XsEmailClient.class, XsEmailClient::new)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThatThrownBy(
                                    () -> ctx.getBean(MessageDispatcher.class).dispatch(mail(B2B)))
                            .isInstanceOf(ChannelTemporaryException.class)
                            .hasMessageContaining("PANDORA_ENABLED");
                });
        assertThat(retail.commands).isEmpty();
        assertThat(dedicated.commands).isEmpty();
    }
}
