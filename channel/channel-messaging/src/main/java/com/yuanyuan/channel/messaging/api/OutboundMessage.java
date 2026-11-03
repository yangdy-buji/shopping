package com.yuanyuan.channel.messaging.api;

import java.util.Objects;

/**
 * 待发送的一条消息（与供应商无关）。收件地址与正文含个人信息：只用于本次发送，渠道模块不记录、不进日志与指标。
 *
 * @param channel 渠道
 * @param to 收件地址：EMAIL 为邮箱，SMS 为 E.164 手机号
 * @param subject 主题，可为空；供应商不支持主题（{@link ChannelProvider.Capabilities#subject()} 为 false，如短信）时忽略
 * @param textBody 纯文本正文（必填，所有供应商都发送）
 * @param htmlBody HTML 正文，可为空；供应商不支持 HTML 时只发纯文本
 */
public record OutboundMessage(MessageChannel channel, String to, String subject, String textBody, String htmlBody) {

    public OutboundMessage {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(textBody, "textBody");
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
