package com.yuanyuan.notification.api;

import java.util.Map;

/**
 * 同步发送（通知与统计 §6）：只用于验证码、账户安全提醒等必须立即送达、且不对应领域事件的消息。
 * 幂等键 requestId：同一请求号 + 模板 + 渠道 + 收件人只发送一次，重复调用返回首次结果。
 */
public interface NotificationSendApi {

    SendResult sendNow(SendNowCommand cmd);

    /**
     * @param channel EMAIL（一期）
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

    /** @param status SENT / SUPPRESSED / FAILED */
    record SendResult(String messageNo, String status) {}
}
