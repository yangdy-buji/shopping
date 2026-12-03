package com.yuanyuan.spi.messaging;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 短信端口（中国站 cn-#27 起有阿里云短信包 {@code messaging-aliyun-sms}）。结果与异常的约定同 {@link EmailPort#send}。 */
public interface SmsPort {

    @SpiOperation(timeoutMs = MessagingTimeouts.SEND_MS)
    SendOutcome send(CallContext ctx, SmsMessage message);
}
