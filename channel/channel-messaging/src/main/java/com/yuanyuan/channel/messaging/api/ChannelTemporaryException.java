package com.yuanyuan.channel.messaging.api;

/**
 * 渠道临时故障（连接失败、超时、4xx 限流、鉴权失败）：这次没发出去，稍后可以再试（{@link ChannelProvider#send} 的约定）。
 * 消息不含收件地址，也不带原始异常：JavaMail 的异常文本会回显地址，而事件发布登记会把监听器异常写进日志。
 */
public class ChannelTemporaryException extends RuntimeException {

    private final String code;

    public ChannelTemporaryException(MessagingError error, String detail) {
        super(detail);
        this.code = error.code();
    }

    /** 错误码：同步发送不重投时写入发送日志。 */
    public String code() {
        return code;
    }
}
