package com.yuanyuan.spi.messaging;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 短信端口（一期没有短信供应商，留给接入 Twilio 等时用）。结果与异常的约定同 {@link EmailPort#send}。 */
public interface SmsPort {

    @SpiOperation(timeoutMs = MessagingTimeouts.SEND_MS)
    SendOutcome send(CallContext ctx, SmsMessage message);
}
