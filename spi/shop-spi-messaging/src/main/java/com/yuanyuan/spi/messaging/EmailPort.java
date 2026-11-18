package com.yuanyuan.spi.messaging;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 邮件端口。 */
public interface EmailPort {

    /**
     * 发一封邮件。
     *
     * <ul>
     *   <li>供应商受理：{@link SendOutcome.Accepted}（带供应商侧的消息 id，回执、退信与投诉关联用）；
     *   <li>供应商明确拒绝（5xx、地址无效、邮件构造错，重试也不会成功）：{@link SendOutcome.Rejected}，不抛异常；
     *   <li>这次没发出去、稍后可以再试（连接失败、超时、4xx 限流）：抛 {@code SpiException}（{@code RETRYABLE} / {@code RATE_LIMITED}）；鉴权失败抛
     *       {@code AUTH_FAILED}（凭证配置问题，修好后应继续投递，不能判终态）。
     * </ul>
     *
     * 声明了 {@code EMAIL_HTML} 才发送 {@link EmailMessage#htmlBody()}，声明了 {@code EMAIL_HEADERS} 才写附加邮件头；未声明时忽略，不报错。
     * 消息渠道不经运行时熔断（与迁移前一致：邮件可延迟发送，失败按通知的重投处理）。
     */
    @SpiOperation(timeoutMs = MessagingTimeouts.SEND_MS)
    SendOutcome send(CallContext ctx, EmailMessage message);
}
