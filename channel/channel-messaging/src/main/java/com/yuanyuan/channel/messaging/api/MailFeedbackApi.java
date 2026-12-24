package com.yuanyuan.channel.messaging.api;

import java.util.Map;

/**
 * 邮件退信与投诉回调入口（消息契约 1.1 回调端口；通知与统计 §3“退信与投诉回调经 web-hook 验签后进入渠道模块，再写通知模块的抑制名单”）。
 * web-hook 把原始字节与小写请求头原样交进来；本模块经 SPI 运行时调该提供方的接入包验签、解析，同事务为每个硬退信或投诉地址发布
 * {@code ChannelMailFeedbackEvent}（只带邮箱哈希），notification 监听后写抑制名单。
 *
 * <ul>
 *   <li>验签失败、连接不存在或不属于该提供方：{@code BizException(CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID)}，web-hook 回 400；
 *   <li>包不可用、被停用、超时：{@code BizException(CHANNEL_EMAIL_UNAVAILABLE)}（类别 UNAVAILABLE），web-hook 回 503，供应商按自己的策略重投；
 *   <li>供应商重投同一回调会再发一次事件：抑制名单写入是幂等的，不去重。
 * </ul>
 */
public interface MailFeedbackApi {

    /**
     * @param provider 提供方 code（resend / ses），不区分大小写
     * @param connectionId 连接 id（如 resend-main）
     */
    FeedbackAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body);

    /**
     * @param provider 提供方 code（小写）
     * @param eventId 供应商侧的回调 id
     * @param status PUBLISHED（发布了 {@code count} 条事件）/ IGNORED（验签通过、无需处理）
     */
    record FeedbackAck(String provider, String eventId, String status, int count) {}
}
