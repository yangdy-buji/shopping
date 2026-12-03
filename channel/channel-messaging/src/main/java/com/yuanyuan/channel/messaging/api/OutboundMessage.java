package com.yuanyuan.channel.messaging.api;

import java.util.Map;
import java.util.Objects;

/**
 * 待发送的一条消息（与供应商无关）。收件地址与正文含个人信息：只用于本次发送，渠道模块不记录、不进日志与指标。
 *
 * @param channel 渠道
 * @param to 收件地址：EMAIL 为邮箱，SMS 为 E.164 手机号
 * @param subject 主题，可为空；供应商不支持主题（{@link ChannelProvider.Capabilities#subject()} 为 false，如短信）时忽略
 * @param textBody 纯文本正文（必填，所有供应商都发送）
 * @param htmlBody HTML 正文，可为空；供应商不支持 HTML 时只发纯文本
 * @param headers 附加邮件头（如 List-Unsubscribe，RFC 8058）；不支持的渠道忽略
 * @param promotional 营销类（通知与统计 §3：事务类与营销类分开发送，邮件供应商可用单独的发件人 / 子域）
 * @param bizIdentity 业务身份编码（如 {@code self.voyageseek.2b}，b2b-#20）：决定用哪个连接（SMTP 账号与发件人）；为空用站点身份
 *     {@code shop.biz.site-identity}。不叫 bizCode：带 bizCode 的 api record 只能有规范构造器（BizCodeConstructorGuardTest），这里要保留旧构造器
 * @param messageNo 通知发送日志的消息号（可空）：重投时不变，经 xs 发信时作幂等键（b2b-#40）；不含个人信息
 * @param templateCode 通知模板编码（可空）：模板短信供应商按它选模板（中国站 cn-#27）
 * @param templateParams 模板变量（可空即空 Map）：含验证码等个人信息，只用于本次发送
 */
public record OutboundMessage(
        MessageChannel channel,
        String to,
        String subject,
        String textBody,
        String htmlBody,
        Map<String, String> headers,
        boolean promotional,
        String bizIdentity,
        String messageNo,
        String templateCode,
        Map<String, String> templateParams) {

    public OutboundMessage {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(textBody, "textBody");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        bizIdentity = bizIdentity == null || bizIdentity.isBlank() ? null : bizIdentity.trim();
        messageNo = messageNo == null || messageNo.isBlank() ? null : messageNo.trim();
        templateCode = templateCode == null || templateCode.isBlank() ? null : templateCode.trim();
        templateParams = templateParams == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(templateParams.entrySet().stream()
                        .filter(e -> e.getKey() != null && e.getValue() != null)
                        .collect(java.util.stream.Collectors.toMap(
                                java.util.Map.Entry::getKey,
                                java.util.Map.Entry::getValue,
                                (a, b) -> b,
                                java.util.LinkedHashMap::new)));
    }

    /** 指定业务身份与消息号，没有模板信息（中国站之前的形状）。 */
    public OutboundMessage(
            MessageChannel channel,
            String to,
            String subject,
            String textBody,
            String htmlBody,
            Map<String, String> headers,
            boolean promotional,
            String bizIdentity,
            String messageNo) {
        this(channel, to, subject, textBody, htmlBody, headers, promotional, bizIdentity, messageNo, null, Map.of());
    }

    /** 指定业务身份，没有消息号。 */
    public OutboundMessage(
            MessageChannel channel,
            String to,
            String subject,
            String textBody,
            String htmlBody,
            Map<String, String> headers,
            boolean promotional,
            String bizIdentity) {
        this(channel, to, subject, textBody, htmlBody, headers, promotional, bizIdentity, null);
    }

    /** 站点身份（零售）。 */
    public OutboundMessage(
            MessageChannel channel,
            String to,
            String subject,
            String textBody,
            String htmlBody,
            Map<String, String> headers,
            boolean promotional) {
        this(channel, to, subject, textBody, htmlBody, headers, promotional, null);
    }

    public OutboundMessage(MessageChannel channel, String to, String subject, String textBody, String htmlBody) {
        this(channel, to, subject, textBody, htmlBody, Map.of(), false);
    }

    /** 邮件（纯文本）。 */
    public static OutboundMessage email(String to, String subject, String textBody) {
        return new OutboundMessage(MessageChannel.EMAIL, to, subject, textBody, null);
    }

    /** 不输出收件地址与正文，防止被日志或断言信息带出。 */
    @Override
    public String toString() {
        return "OutboundMessage[channel=" + channel + "]";
    }
}
