package com.yuanyuan.spi.messaging;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 退信与投诉回调端口（契约 1.1）：平台把回调的原始请求交给包，包用本连接的签名密钥验签并解析。
 *
 * <ul>
 *   <li>验签失败、时间戳超出容忍窗口、签名密钥未配置、请求体不是回调事件：抛 {@code SpiException}（{@code INVALID_REQUEST}，原因码
 *       {@link MessagingReasons#FEEDBACK_SIGNATURE_INVALID}），平台回 400；
 *   <li>验签通过、但不是硬退信或投诉（送达、打开、软退信……）：返回空的 {@link FeedbackBatch#items()}，平台回 2xx 并忽略；
 *   <li>异常消息不含收件地址；不在包内重试。
 * </ul>
 */
public interface FeedbackPort {

    @SpiOperation(timeoutMs = MessagingTimeouts.FEEDBACK_MS)
    FeedbackBatch parse(CallContext ctx, FeedbackRequest request);
}
