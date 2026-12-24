package com.yuanyuan.web.hook.messaging;

import com.yuanyuan.channel.messaging.api.MailFeedbackApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 邮件退信与投诉回调（API 与鉴权规范 §10“/webhooks/{渠道}”；通知与统计 §3；消息契约 1.1）：原始字节请求体与小写请求头原样交给 channel-messaging
 * {@link MailFeedbackApi}（按该连接的签名密钥验签 → 每个地址一条事件 → notification 写抑制名单），快速回 2xx。验签失败 400、接入包不可用 503。
 * 在供应商后台登记 {@code https://hooks.{base}/webhooks/messaging/resend/resend-main}（Resend）；SES 经 SNS 时为 {@code …/ses/ses-main}。不编排业务、不读写表。
 */
@Tag(name = "webhook-messaging")
@RestController
class MessagingWebhookController {

    private final MailFeedbackApi feedback;

    MessagingWebhookController(MailFeedbackApi feedback) {
        this.feedback = feedback;
    }

    record FeedbackAck(boolean received, String status, int count) {}

    @Operation(summary = "邮件退信与投诉回调（按连接验签；code 不区分大小写）")
    @PostMapping(path = "/webhooks/messaging/{code:[A-Za-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}")
    FeedbackAck receive(
            @PathVariable String code,
            @PathVariable String connectionId,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        MailFeedbackApi.FeedbackAck ack =
                feedback.receive(code, connectionId, WebhookRequests.headers(request), WebhookRequests.body(body));
        return new FeedbackAck(true, ack.status(), ack.count());
    }
}
