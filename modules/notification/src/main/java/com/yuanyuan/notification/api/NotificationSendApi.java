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
 *       验证码（AUTH_OTP）与 B2B 登录链接（过期就没有意义）、弃购提醒只试一次，临时故障记 FAILED（CHANNEL_EMAIL_UNAVAILABLE），调用方按结果处理；
 *   <li>{@link #sendForEvent}：事件监听器用。临时故障抛出，事件保持未完成，由补投带退避重试。
 * </ul>
 */
public interface NotificationSendApi {

    SendResult sendNow(SendNowCommand cmd);

    /** 同 {@link #sendNow(SendNowCommand)}，另带业务身份、语言与回信地址（b2b-#20）。重投时三项与首发相同。 */
    SendResult sendNow(SendNowCommand cmd, SendOptions options);

    /**
     * 事件监听器发送：幂等键同 {@link #sendNow}。这次没有结果时抛异常（临时故障，或还没到下一次尝试时间、另一方正在发），
     * 监听器不要捕获：事件发布登记保持未完成才会补投。次数用尽记 FAILED（NOTIFY_RETRY_EXHAUSTED）后正常返回。
     */
    SendResult sendForEvent(SendNowCommand cmd);

    /** 同 {@link #sendForEvent(SendNowCommand)}，另带选项；事件补投时监听器要传同样的选项（语言以首次占位时选定的为准）。 */
    SendResult sendForEvent(SendNowCommand cmd, SendOptions options);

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
     * @param recipientType BUYER / ADMIN / GUEST / B2B_CONTACT。B2B_CONTACT 的 id 是采购商联系人 id（与买家 id 可能相同）：只用 address 发送，
     *     不按 id 解析任何人（b2b-#20）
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
     * 发送选项（b2b-#20）。不放进 {@link SendNowCommand}：它有 70 多处调用。空白一律按没有处理。
     *
     * @param bizIdentity 业务身份编码，决定发信连接与发件人；为空用站点身份（零售）。不叫 bizCode：末位是可空的 replyTo，
     *     会被 BizCodeConstructorGuardTest 当成没传身份
     * @param locale 模板语言（如 {@code zh-CN}），直接按它选；该语言没有 ACTIVE 版本时用 {@code en-US}。为空时按收件人解析（B2B_CONTACT 用 en-US）
     * @param replyTo 回信地址（单个裸邮箱，不含显示名）；不是邮箱或带换行时拒绝（COMMON_INVALID_ARGUMENT）。只对邮件有效
     */
    record SendOptions(String bizIdentity, String locale, String replyTo) {

        public static final SendOptions NONE = new SendOptions(null, null, null);

        public SendOptions {
            bizIdentity = blankToNull(bizIdentity);
            locale = blankToNull(locale);
            replyTo = blankToNull(replyTo);
        }

        public static SendOptions of(String bizIdentity, String locale) {
            return new SendOptions(bizIdentity, locale, null);
        }

        private static String blankToNull(String s) {
            return s == null || s.isBlank() ? null : s.strip();
        }

        /** 不输出回信地址。 */
        @Override
        public String toString() {
            return "SendOptions[bizIdentity=" + bizIdentity + ", locale=" + locale + "]";
        }
    }

    /**
     * @param status SENT / SUPPRESSED / FAILED；PENDING 表示正在发送、等待重投，或调用方处在事务中、登记到提交后发送（此时 messageNo 可能为空）
     */
    record SendResult(String messageNo, String status) {}
}
