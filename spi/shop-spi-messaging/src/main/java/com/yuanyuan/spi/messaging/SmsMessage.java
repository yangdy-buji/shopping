package com.yuanyuan.spi.messaging;

import java.util.Objects;

/**
 * 一条待发送的短信。手机号与正文含个人信息，{@code toString} 不输出。
 *
 * @param to E.164 手机号
 * @param textBody 正文
 * @param promotional 营销类（与事务类分开发送）
 */
public record SmsMessage(String to, String textBody, boolean promotional) {

    public SmsMessage {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(textBody, "textBody");
    }

    @Override
    public String toString() {
        return "SmsMessage[promotional=" + promotional + "]";
    }
}
