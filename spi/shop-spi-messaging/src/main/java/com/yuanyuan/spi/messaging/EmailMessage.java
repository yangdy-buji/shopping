package com.yuanyuan.spi.messaging;

import java.util.Map;
import java.util.Objects;

/**
 * 一封待发送的邮件（与供应商无关）。收件地址与正文含个人信息，{@code toString} 不输出。
 *
 * @param to 收件地址（可带显示名，如 {@code Jane <jane@example.com>}）
 * @param subject 主题，可为空（按空主题发送）
 * @param textBody 纯文本正文（必填）
 * @param htmlBody HTML 正文，可为空；为空时只发纯文本
 * @param headers 附加邮件头（如 List-Unsubscribe、List-Unsubscribe-Post，RFC 8058）；包写入前去掉换行
 * @param promotional 营销类（通知与统计 §3：事务类与营销类分开发送，供应商可用单独的发件人 / 子域）
 */
public record EmailMessage(
        String to, String subject, String textBody, String htmlBody, Map<String, String> headers, boolean promotional) {

    public EmailMessage {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(textBody, "textBody");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    /** 不输出收件地址、主题、正文与邮件头的值（退订链接带令牌）。 */
    @Override
    public String toString() {
        return "EmailMessage[html=" + (htmlBody != null) + ", headers=" + headers.keySet() + ", promotional="
                + promotional + "]";
    }
}
