package com.yuanyuan.channel.messaging.application;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailMessage;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.messaging.SendOutcome;
import com.yuanyuan.spi.messaging.SmsMessage;
import com.yuanyuan.spi.runtime.EffectiveConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 消息接入包在平台侧的 {@link ChannelProvider}（平台 SPI 计划 M1）：{@link RoutingMessageDispatcher} 像对待进程内供应商一样路由到它，它经 {@link SpiInvoker}
 * 调用接入包（契约 {@link MessagingProvider}），负责平台 DTO 与契约模型互转、把结果翻译回迁移前的约定。
 *
 * <ul>
 *   <li>业务身份：{@link OutboundMessage#bizIdentity()} 为空用站点身份 {@code shop.biz.site-identity}（缺省 {@code vsmall.2c}）；按 code 定向调用
 *       （{@code byCode}，code 即路由 {@code shop.messaging.routes.<渠道>}），连接取身份链上 {@code capabilities.messaging.settings.<code>.connection}
 *       （零售 {@code smtp-main}，{@code self.voyageseek.2b} 为 {@code smtp-b2b}）
 *   <li>消息指定的身份必须在自己的身份链上绑定了这个提供方与连接，否则终态失败 {@code CHANNEL_MESSAGING_NO_PROVIDER}（b2b-#20）：{@code byCode}
 *       不看绑定，没有连接配置时会落到默认连接 {@code smtp-main}，那样 B2B 邮件会用零售的发件人悄悄发出去
 *   <li>{@link SendOutcome.Accepted} → {@link SendReceipt}（provider = code，与迁移前写入发送日志的 provider 相同）
 *   <li>{@link SendOutcome.Rejected} → {@code BizException(CHANNEL_EMAIL_REJECTED)}，不带原因（调用方记 FAILED 终态）
 *   <li>任何 {@link SpiException}（临时故障、限流、鉴权失败、超时、包不可用或被停用、熔断……）→ {@link ChannelTemporaryException}
 *       （{@code CHANNEL_EMAIL_UNAVAILABLE}），不带原始异常（#302：事件发布登记会把监听器异常写进日志）：包没加载时邮件进重投而不是判死
 *   <li>不经熔断（与迁移前一致；契约方法没有 {@code breaker = true}）
 * </ul>
 */
final class MessagingSpiAdapter implements ChannelProvider {

    private static final Logger log = LoggerFactory.getLogger(MessagingSpiAdapter.class);

    private static final Capabilities EMAIL = new Capabilities(true, true);
    private static final Capabilities SMS = new Capabilities(false, false);

    private final SpiInvoker invoker;
    private final MessageChannel channel;
    private final String code;
    private final String siteIdentity;

    MessagingSpiAdapter(SpiInvoker invoker, MessageChannel channel, String code, String siteIdentity) {
        if (channel == MessageChannel.INBOX) {
            throw new IllegalArgumentException("INBOX is delivered by notification, not by a messaging package");
        }
        this.invoker = invoker;
        this.channel = channel;
        this.code = code;
        this.siteIdentity = siteIdentity;
    }

    @Override
    public MessageChannel channel() {
        return channel;
    }

    @Override
    public String code() {
        return code;
    }

    /** 邮件：主题、HTML 都交给包（包没有声明 EMAIL_HTML 时自己只发纯文本）；短信：只有正文。 */
    @Override
    public Capabilities capabilities() {
        return channel == MessageChannel.EMAIL ? EMAIL : SMS;
    }

    @Override
    public SendReceipt send(OutboundMessage message) {
        String identity = message.bizIdentity() == null ? siteIdentity : message.bizIdentity();
        if (message.bizIdentity() != null) {
            requireBound(identity);
        }
        SendOutcome outcome;
        try {
            outcome = invoker.provider(MessagingProvider.class, BizContext.of(identity))
                    .byCode(code)
                    .call((p, ctx) -> channel == MessageChannel.EMAIL
                            ? p.email()
                                    .orElseThrow(() -> SpiException.unsupported("email"))
                                    .send(ctx, toEmail(message))
                            : p.sms()
                                    .orElseThrow(() -> SpiException.unsupported("sms"))
                                    .send(
                                            ctx,
                                            new SmsMessage(message.to(), message.textBody(), message.promotional())));
        } catch (SpiException e) {
            throw temporary(e);
        }
        return switch (outcome) {
            case SendOutcome.Accepted a -> new SendReceipt(channel, code, a.providerMessageId());
            case SendOutcome.Rejected r -> {
                log.warn("message rejected by provider {}: reason={} {}", code, r.reasonCode(), r.detail());
                throw new BizException(
                        MessagingError.CHANNEL_EMAIL_REJECTED, MessagingError.CHANNEL_EMAIL_REJECTED.defaultMessage());
            }
        };
    }

    /** 指定的身份没有绑定（含编码不合法）：配置或调用方错误，重试无意义，抛业务异常，由调用方记 FAILED。 */
    private void requireBound(String identity) {
        if (BizIdentity.isValid(identity)
                && MessagingConfiguration.boundCodes(invoker, identity).contains(code)
                && invoker.effectiveConfig(identity).stream().anyMatch(this::isOwnConnection)) {
            return;
        }
        log.error("no messaging connection bound: identity={} provider={}", identity, code);
        throw new BizException(
                MessagingError.CHANNEL_MESSAGING_NO_PROVIDER,
                MessageText.variant(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER, "channel", channel.key()));
    }

    private boolean isOwnConnection(EffectiveConfig.Entry e) {
        return e.path().equals("capabilities.messaging.settings." + code + ".connection")
                && !e.value().isBlank();
    }

    static EmailMessage toEmail(OutboundMessage m) {
        return new EmailMessage(m.to(), m.subject(), m.textBody(), m.htmlBody(), m.headers(), m.promotional());
    }

    /** 消息里只有分类与包给的说明（TCK 保证不含收件地址），不带原始异常。 */
    static ChannelTemporaryException temporary(SpiException e) {
        return new ChannelTemporaryException(
                MessagingError.CHANNEL_EMAIL_UNAVAILABLE,
                "messaging " + e.kind() + (e.notSent() ? " (not sent)" : "") + ": " + e.getMessage());
    }

    @Override
    public String toString() {
        return "MessagingSpiAdapter[" + channel.key() + ":" + code + "]";
    }
}
