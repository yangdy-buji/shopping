package com.yuanyuan.channel.messaging.application;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.channel.messaging.infrastructure.xs.XsEmailClient;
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
import com.yuanyuan.spi.runtime.config.ConnectionSettings;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 消息接入包在平台侧的 {@link ChannelProvider}（平台 SPI 计划 M1）：{@link RoutingMessageDispatcher} 像对待进程内供应商一样路由到它，它经 {@link SpiInvoker}
 * 调用接入包（契约 {@link MessagingProvider}），负责平台 DTO 与契约模型互转、把结果翻译回迁移前的约定。
 *
 * <ul>
 *   <li>业务身份：{@link OutboundMessage#bizIdentity()} 为空用站点身份 {@code shop.biz.site-identity}（启动时写入 {@code SiteIdentity}，美国站 {@code vsmall.2c}）；按 code 定向调用
 *       （{@code byCode}，code 即路由 {@code shop.messaging.routes.<渠道>}），连接取身份链上 {@code capabilities.messaging.settings.<code>.connection}
 *       （零售 {@code smtp-main}，{@code self.voyageseek.2b} 为 {@code smtp-b2b-shared} 或 {@code smtp-b2b}）
 *   <li>消息指定的身份必须在自己的身份链上绑定了这个提供方与已登记的连接，邮件还要有发件人（{@code from} 为空时接入包会用 VS Mall 的缺省发件人），否则终态失败 {@code CHANNEL_MESSAGING_NO_PROVIDER}（b2b-#20）：{@code byCode}
 *       不看绑定，没有连接配置时会落到默认连接 {@code smtp-main}，那样 B2B 邮件会用零售的发件人悄悄发出去
 *   <li>{@link SendOutcome.Accepted} → {@link SendReceipt}（provider = code，与迁移前写入发送日志的 provider 相同）
 *   <li>{@link SendOutcome.Rejected} → {@code BizException(CHANNEL_EMAIL_REJECTED)}，不带原因（调用方记 FAILED 终态）
 *   <li>任何 {@link SpiException}（临时故障、限流、鉴权失败、超时、包不可用或被停用、熔断……）→ {@link ChannelTemporaryException}
 *       （{@code CHANNEL_EMAIL_UNAVAILABLE}），不带原始异常（#302：事件发布登记会把监听器异常写进日志）：包没加载时邮件进重投而不是判死
 *   <li>不经熔断（与迁移前一致；契约方法没有 {@code breaker = true}）
 *   <li>指定身份的连接属于 provider {@code xs-email}（{@code B2B_MAIL_CONNECTION=xs-b2b}，b2b-#40）：不经接入包，改由 {@link XsEmailClient} 经 Pandora RPC
 *       调 xs 发出（参数为连接上的、身份上的覆盖），回执的 provider 为 {@code xs-email}；xs 不可用时同样是 {@link ChannelTemporaryException}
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
    private final Function<String, Optional<ConnectionSettings>> connections;
    private final XsEmailClient xs;

    MessagingSpiAdapter(SpiInvoker invoker, MessageChannel channel, String code, String siteIdentity) {
        this(invoker, channel, code, siteIdentity, id -> Optional.empty());
    }

    MessagingSpiAdapter(
            SpiInvoker invoker,
            MessageChannel channel,
            String code,
            String siteIdentity,
            Function<String, Optional<ConnectionSettings>> connections) {
        this(invoker, channel, code, siteIdentity, connections, null);
    }

    /**
     * @param connections 按 id 取登记的连接（只用来核对指定身份的连接，凭证不在其中）
     * @param xs xs 邮件客户端（b2b-#40）；为空时 provider 为 {@code xs-email} 的连接发信记临时失败
     */
    MessagingSpiAdapter(
            SpiInvoker invoker,
            MessageChannel channel,
            String code,
            String siteIdentity,
            Function<String, Optional<ConnectionSettings>> connections,
            XsEmailClient xs) {
        if (channel == MessageChannel.INBOX) {
            throw new IllegalArgumentException("INBOX is delivered by notification, not by a messaging package");
        }
        this.invoker = invoker;
        this.channel = channel;
        this.code = code;
        this.siteIdentity = siteIdentity;
        this.connections = connections;
        this.xs = xs;
    }

    @Override
    public MessageChannel channel() {
        return channel;
    }

    @Override
    public String code() {
        return code;
    }

    /** 邮件：主题、HTML 都交给包（包没有声明 EMAIL_HTML 时自己只发纯文本）；短信：正文与模板编码、变量（cn-#27）。 */
    @Override
    public Capabilities capabilities() {
        return channel == MessageChannel.EMAIL ? EMAIL : SMS;
    }

    @Override
    public SendReceipt send(OutboundMessage message) {
        String identity = message.bizIdentity() == null ? siteIdentity : message.bizIdentity();
        if (message.bizIdentity() != null) {
            Bound bound = requireBound(identity);
            if (XsEmailClient.PROVIDER.equals(bound.connection().provider())) {
                return viaXs(message, bound, identity);
            }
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
                                            new SmsMessage(
                                                    message.to(),
                                                    message.textBody(),
                                                    message.promotional(),
                                                    message.templateCode(),
                                                    message.templateParams())));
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

    /** b2b-#40：连接属于 xs-email 时经 Pandora RPC 发出（只有邮件；xs 客户端不在时记临时失败）。 */
    private SendReceipt viaXs(OutboundMessage message, Bound bound, String identity) {
        if (channel != MessageChannel.EMAIL) {
            throw noProvider(identity);
        }
        if (xs == null) {
            throw new ChannelTemporaryException(
                    MessagingError.CHANNEL_EMAIL_UNAVAILABLE, "xs-email unavailable: no xs email client");
        }
        return xs.send(message, bound.settings(), identity);
    }

    /** 指定身份的连接与合并后的参数（身份上的覆盖连接上的，不含 {@code connection} 本身）。 */
    record Bound(ConnectionSettings connection, Map<String, String> settings) {}

    /** 指定的身份没有绑定（含编码不合法）：配置或调用方错误，重试无意义，抛业务异常，由调用方记 FAILED。 */
    private Bound requireBound(String identity) {
        Optional<Bound> bound = BizIdentity.isValid(identity) ? bound(identity) : Optional.empty();
        if (bound.isPresent()) {
            return bound.get();
        }
        throw noProvider(identity);
    }

    private BizException noProvider(String identity) {
        log.error("no messaging connection bound: identity={} provider={}", identity, code);
        return new BizException(
                MessagingError.CHANNEL_MESSAGING_NO_PROVIDER,
                MessageText.variant(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER, "channel", channel.key()));
    }

    private Optional<Bound> bound(String identity) {
        if (!MessagingConfiguration.boundCodes(invoker, identity).contains(code)) {
            return Optional.empty();
        }
        String prefix = "capabilities.messaging.settings." + code + ".";
        Map<String, String> settings = invoker.effectiveConfig(identity).stream()
                .filter(e -> e.path().startsWith(prefix))
                .collect(Collectors.toMap(e -> e.path().substring(prefix.length()), EffectiveConfig.Entry::value));
        // 身份上的参数覆盖连接的（与运行时相同）
        return Optional.ofNullable(settings.get("connection"))
                .flatMap(connections)
                .map(c -> {
                    Map<String, String> merged = new LinkedHashMap<>(c.settings());
                    settings.forEach((k, v) -> {
                        if (!"connection".equals(k)) {
                            merged.put(k, v);
                        }
                    });
                    return new Bound(c, merged);
                })
                .filter(b -> channel != MessageChannel.EMAIL
                        || !b.settings().getOrDefault("from", "").isBlank());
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
