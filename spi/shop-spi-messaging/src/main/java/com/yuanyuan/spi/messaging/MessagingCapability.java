package com.yuanyuan.spi.messaging;

/** 消息能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code MessagingProviderTck} 校验）。 */
public enum MessagingCapability {
    /** 发邮件（邮件端口）。 */
    EMAIL,
    /** 邮件带 HTML 正文（邮件端口；未声明时只发纯文本）。 */
    EMAIL_HTML,
    /** 写附加邮件头，如 List-Unsubscribe（邮件端口；未声明时忽略）。 */
    EMAIL_HEADERS,
    /** 发短信（短信端口）。 */
    SMS,
    /** 退信与投诉回调验签与解析（回调端口，契约 1.1）。 */
    EMAIL_FEEDBACK
}
