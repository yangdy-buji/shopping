package com.yuanyuan.notification.api;

/**
 * 抑制名单写入（通知与统计 §3、§4）：渠道回调（SES 退信与投诉、Twilio STOP；外部账号到位后经 web-hook → 渠道模块）调用。
 * 只存地址哈希。这些原因对事务类消息同样生效（scope = ALL）；退订（scope = MARKETING）由偏好服务维护，重新同意也不会清除本接口写入的记录。
 */
public interface SuppressionApi {

    /**
     * @param channel EMAIL / SMS
     * @param address 明文只用于计算哈希
     */
    void suppress(String channel, String address, Reason reason);

    enum Reason {
        HARD_BOUNCE,
        COMPLAINT,
        STOP,
        MANUAL
    }
}
