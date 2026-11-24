package com.yuanyuan.channel.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 消息渠道 SPI 路由（变更 iteration-4 #220–#221）。 */
class RoutingMessageDispatcherTest {

    static final OutboundMessage MAIL =
            new OutboundMessage(MessageChannel.EMAIL, "buyer@example.com", "Hi", "text body", "<p>html</p>");

    @Test
    void routesToTheConfiguredProviderAmongSeveralForOneChannel() {
        Fake smtp = new Fake(MessageChannel.EMAIL, "smtp", true, true);
        Fake ses = new Fake(MessageChannel.EMAIL, "ses", true, true);
        RoutingMessageDispatcher d =
                new RoutingMessageDispatcher(List.of(smtp, ses), Map.of(MessageChannel.EMAIL, "ses"), null);

        SendReceipt r = d.dispatch(MAIL);

        assertThat(r.provider()).isEqualTo("ses");
        assertThat(ses.sent).hasSize(1);
        assertThat(smtp.sent).isEmpty();
        assertThat(d.routeOf(MessageChannel.EMAIL)).contains("ses");
    }

    @Test
    void switchingTheRouteConfigSwitchesTheProviderWithoutCodeChanges() {
        Fake smtp = new Fake(MessageChannel.EMAIL, "smtp", true, true);
        Fake ses = new Fake(MessageChannel.EMAIL, "ses", true, true);
        assertThat(new RoutingMessageDispatcher(List.of(smtp, ses), Map.of(MessageChannel.EMAIL, "smtp"), null)
                        .dispatch(MAIL)
                        .provider())
                .isEqualTo("smtp");
        assertThat(new RoutingMessageDispatcher(List.of(smtp, ses), Map.of(MessageChannel.EMAIL, " ses "), null)
                        .dispatch(MAIL)
                        .provider())
                .isEqualTo("ses");
    }

    @Test
    void aSingleProviderIsUsedWhenNoRouteIsConfigured() {
        Fake smtp = new Fake(MessageChannel.EMAIL, "smtp", true, true);
        RoutingMessageDispatcher d =
                new RoutingMessageDispatcher(List.of(smtp), Map.of(MessageChannel.EMAIL, ""), null);
        assertThat(d.dispatch(MAIL).provider()).isEqualTo("smtp");
    }

    @Test
    void channelWithoutAProviderFailsExplicitlyAndIsCounted() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RoutingMessageDispatcher d = new RoutingMessageDispatcher(
                List.of(new Fake(MessageChannel.EMAIL, "smtp", true, true)), Map.of(), meters);

        assertThatThrownBy(() ->
                        d.dispatch(new OutboundMessage(MessageChannel.SMS, "+14155550100", null, "code 123456", null)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    assertThat(((BizException) e).code())
                            .isEqualTo(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER.code());
                    // 异常信息不含收件地址与正文
                    assertThat(e.getMessage()).doesNotContain("+14155550100", "123456");
                });
        assertThat(d.routeOf(MessageChannel.SMS)).isEmpty();
        assertThat(meters.get(RoutingMessageDispatcher.METRIC)
                        .tags("channel", "sms", "provider", "none", "outcome", "no_provider")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void routeToAnUnregisteredProviderFailsAtStartup() {
        assertThatThrownBy(() -> new RoutingMessageDispatcher(
                        List.of(new Fake(MessageChannel.EMAIL, "smtp", true, true)),
                        Map.of(MessageChannel.EMAIL, "sendgrid"),
                        null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sendgrid");
        // 渠道不匹配也算未注册：邮件供应商不能被配成短信路由
        assertThatThrownBy(() -> new RoutingMessageDispatcher(
                        List.of(new Fake(MessageChannel.EMAIL, "smtp", true, true)),
                        Map.of(MessageChannel.SMS, "smtp"),
                        null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void severalProvidersWithoutARouteOrDuplicateCodesFailAtStartup() {
        assertThatThrownBy(() -> new RoutingMessageDispatcher(
                        List.of(
                                new Fake(MessageChannel.EMAIL, "smtp", true, true),
                                new Fake(MessageChannel.EMAIL, "ses", true, true)),
                        Map.of(),
                        null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RoutingMessageDispatcher(
                        List.of(
                                new Fake(MessageChannel.EMAIL, "smtp", true, true),
                                new Fake(MessageChannel.EMAIL, "smtp", true, true)),
                        Map.of(MessageChannel.EMAIL, "smtp"),
                        null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate");
    }

    @Test
    void providersOfDifferentChannelsAreRoutedIndependently() {
        Fake smtp = new Fake(MessageChannel.EMAIL, "smtp", true, true);
        Fake sms = new Fake(MessageChannel.SMS, "twilio", false, false);
        RoutingMessageDispatcher d = new RoutingMessageDispatcher(
                List.of(smtp, sms), Map.of(MessageChannel.EMAIL, "smtp", MessageChannel.SMS, "twilio"), null);

        d.dispatch(MAIL);
        d.dispatch(new OutboundMessage(MessageChannel.SMS, "+14155550100", "ignored", "text", "<b>x</b>"));

        assertThat(smtp.sent).hasSize(1);
        assertThat(sms.sent).hasSize(1);
        // 不支持主题与 HTML 的供应商收不到这两部分
        assertThat(sms.sent.getFirst().subject()).isNull();
        assertThat(sms.sent.getFirst().htmlBody()).isNull();
        assertThat(smtp.sent.getFirst().htmlBody()).isEqualTo("<p>html</p>");
    }

    /** 去掉主题与 HTML 时不能丢身份：丢了就落到站点身份，用零售的发件人发出去（b2b-#20）。 */
    @Test
    void adaptingAMessageKeepsItsBusinessIdentity() {
        Fake sms = new Fake(MessageChannel.SMS, "twilio", false, false);
        RoutingMessageDispatcher d = new RoutingMessageDispatcher(List.of(sms), Map.of(), null);
        d.dispatch(new OutboundMessage(
                MessageChannel.SMS,
                "+14155550100",
                "ignored",
                "text",
                "<b>x</b>",
                Map.of("Reply-To", "a@example.com"),
                false,
                "self.voyageseek.2b"));
        assertThat(sms.sent.getFirst().subject()).isNull();
        assertThat(sms.sent.getFirst().bizIdentity()).isEqualTo("self.voyageseek.2b");
        assertThat(sms.sent.getFirst().headers()).containsKey("Reply-To");
        assertThat(MAIL.bizIdentity()).isNull();
    }

    @Test
    void outcomesAreCountedByChannelAndProviderWithoutAddressTags() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        Fake smtp = new Fake(MessageChannel.EMAIL, "smtp", true, true);
        RoutingMessageDispatcher d = new RoutingMessageDispatcher(List.of(smtp), Map.of(), meters);

        d.dispatch(MAIL);
        smtp.failWith = new BizException(MessagingError.CHANNEL_EMAIL_UNAVAILABLE);
        assertThatThrownBy(() -> d.dispatch(MAIL)).isInstanceOf(BizException.class);
        smtp.failWith = new IllegalStateException("timeout");
        assertThatThrownBy(() -> d.dispatch(MAIL)).isInstanceOf(IllegalStateException.class);

        for (String outcome : List.of("sent", "rejected", "error")) {
            assertThat(meters.get(RoutingMessageDispatcher.METRIC)
                            .tags("channel", "email", "provider", "smtp", "outcome", outcome)
                            .counter()
                            .count())
                    .as(outcome)
                    .isEqualTo(1.0);
        }
        for (Meter m : meters.getMeters()) {
            assertThat(m.getId().getTags().toString()).doesNotContain("buyer@example.com");
        }
    }

    @Test
    void outboundMessageToStringHidesAddressAndBody() {
        assertThat(MAIL.toString()).doesNotContain("buyer@example.com", "text body");
    }

    static class Fake implements ChannelProvider {
        final MessageChannel channel;
        final String code;
        final Capabilities caps;
        final List<OutboundMessage> sent = new ArrayList<>();
        RuntimeException failWith;

        Fake(MessageChannel channel, String code, boolean subject, boolean html) {
            this.channel = channel;
            this.code = code;
            this.caps = new Capabilities(subject, html);
        }

        @Override
        public MessageChannel channel() {
            return channel;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public Capabilities capabilities() {
            return caps;
        }

        @Override
        public SendReceipt send(OutboundMessage message) {
            if (failWith != null) {
                throw failWith;
            }
            sent.add(message);
            return new SendReceipt(channel, code, code + "-" + sent.size());
        }
    }
}
