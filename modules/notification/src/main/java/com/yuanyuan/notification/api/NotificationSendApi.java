package com.yuanyuan.notification.api;

import java.util.Map;

/**
 * 同步发送（通知与统计 §6）：只用于验证码、账户安全提醒等必须立即送达、且不对应领域事件的消息。
 * 幂等键 requestId：同一请求号 + 模板 + 渠道 + 收件人只发送一次，重复调用返回首次结果。
 * 调渠道不在数据库事务内：调用方处在事务中时登记到提交后发送，回滚则不发。
 *
 * <p>重投（变更 iteration-5 #302、#453）：发送日志不存地址与正文。
 * <ul>
 *   <li>{@link #sendNow}：同步调用方用，不抛渠道临时故障。邮件先把地址与变量加密存为重发载荷，临时故障返回 PENDING，由任务按退避重发，到终态删除载荷；
 *       验证码（AUTH_OTP，过期就没有意义）与弃购提醒只试一次，临时故障记 FAILED（CHANNEL_EMAIL_UNAVAILABLE），调用方按结果处理；
 *   <li>{@link #sendForEvent}：事件监听器用。临时故障抛出，事件保持未完成，由补投带退避重试。
 * </ul>
 */
public interface NotificationSendApi {

    SendResult sendNow(SendNowCommand cmd);

    /**
     * 事件监听器发送：幂等键同 {@link #sendNow}。这次没有结果时抛异常（临时故障，或还没到下一次尝试时间、另一方正在发），
     * 监听器不要捕获：事件发布登记保持未完成才会补投。次数用尽记 FAILED（NOTIFY_RETRY_EXHAUSTED）后正常返回。
     */
    SendResult sendForEvent(SendNowCommand cmd);

    /**
     * 映射是否启用且渠道含 EMAIL：sendNow 不查映射，事件以外的周期性提醒（如 API Key 未使用）发信前用它，运营才停得了（变更 iteration-5 #337）。
     * 验证码、账户安全、隐私类必发，不走这里。
     */
    default boolean emailMappingEnabled(String eventType, String recipientRole, String templateCode) {
        return true;
    }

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
     * @param status SENT / SUPPRESSED / FAILED；PENDING 表示正在发送、等待重投，或调用方处在事务中、登记到提交后发送（此时 messageNo 可能为空）
     */
    record SendResult(String messageNo, String status) {}
}
