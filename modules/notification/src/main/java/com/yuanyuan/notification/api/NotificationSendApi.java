package com.yuanyuan.notification.api;

import java.util.Map;

/**
 * 同步发送（通知与统计 §6）：只用于验证码、账户安全提醒等必须立即送达、且不对应领域事件的消息。
 * 幂等键 requestId：同一请求号 + 模板 + 渠道 + 收件人只发送一次，重复调用返回首次结果。
 * 调渠道不在数据库事务内：调用方处在事务中时登记到提交后发送，回滚则不发。
 */
public interface NotificationSendApi {

    SendResult sendNow(SendNowCommand cmd);

    /**
     * @param channel EMAIL / SMS / INBOX（channel-messaging 的 MessageChannel 名称）。一期只有邮件有供应商与模板；
     *     短信没有供应商、站内信尚未实现时记 FAILED（CHANNEL_MESSAGING_NO_PROVIDER / NOTIFY_CHANNEL_NOT_SUPPORTED）；
     *     其他取值抛 NOTIFY_CHANNEL_NOT_SUPPORTED
     * @param recipientType BUYER / ADMIN
     * @param address 收件地址（明文只用于本次发送，日志只存哈希）
     */
    record SendNowCommand(
            String requestId,
            String templateCode,
            String channel,
            String recipientType,
            long recipientId,
            String address,
            Map<String, String> variables) {}

    /**
     * @param status SENT / SUPPRESSED / FAILED；PENDING 表示正在发送，或调用方处在事务中、登记到提交后发送（此时 messageNo 可能为空）
     */
    record SendResult(String messageNo, String status) {}
}
