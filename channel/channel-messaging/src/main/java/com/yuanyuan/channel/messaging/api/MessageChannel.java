package com.yuanyuan.channel.messaging.api;

import java.util.Locale;

/**
 * 消息渠道（通知与统计 §3；与模板表 notification_template.channel 取值一致）。
 * <ul>
 *   <li>EMAIL：外部供应商（一期 SES 的 SMTP 端点，本地 Mailpit），由本模块的 {@link ChannelProvider} 发送；</li>
 *   <li>SMS：外部供应商（设计为 Twilio，一期尚未接入；没有注册供应商时路由明确失败 CHANNEL_MESSAGING_NO_PROVIDER）；</li>
 *   <li>INBOX：站内信，自建（inbox_message 归 notification 模块），不经本模块，本模块不为它注册供应商。</li>
 * </ul>
 * 新增渠道（如 App 推送）在这里加枚举值，再按模块 CLAUDE.md“新增一个渠道 / 供应商”实现。
 */
public enum MessageChannel {
    EMAIL,
    SMS,
    INBOX;

    /** 配置键与指标标签用的小写名（shop.messaging.routes.email）。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
