package com.yuanyuan.web.hook.support;

import com.yuanyuan.channel.open.api.SupportWebhookApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 外部客服工具 webhook（API 与鉴权规范 §10“/webhooks/{渠道}”；变更 iteration-3 #20）：原始字节请求体与小写请求头原样交给 channel-open
 * SupportWebhookApi（验签 → 收件箱 → ChannelTicketEvent），据结果快速回 2xx；验签失败（CHANNEL_OPEN_SIGNATURE_INVALID）与未配置的工具
 * （CHANNEL_OPEN_PROVIDER_UNKNOWN）映射为 400，工具暂时不可用（CHANNEL_OPEN_UNAVAILABLE）503。不编排业务、不读写表。
 *
 * <p>平台 SPI 计划 M2：统一入口 {@code /webhooks/support/{code}/{connectionId}} 用该连接的密钥验签（{@code code} 不区分大小写）；旧路径
 * {@code /webhooks/support/{provider}} 保留为默认连接的别名（W5-9，不删）。两条路径共用一份收件箱，同一事件只发布一次。外部工具后台登记新路径属于上线前配置。
 */
@Tag(name = "webhook-support")
@RestController
class SupportWebhookController {

    private final SupportWebhookApi webhooks;

    SupportWebhookController(SupportWebhookApi webhooks) {
        this.webhooks = webhooks;
    }

    record SupportAck(boolean received, String status) {}

    @Operation(summary = "外部客服工具事件回调（provider：一期 stub；共享密钥 HMAC + 时间戳验签）")
    @PostMapping(path = "/webhooks/support/{provider}")
    SupportAck receive(
            @PathVariable String provider, @RequestBody(required = false) byte[] body, HttpServletRequest request) {
        SupportWebhookApi.WebhookAck ack =
                webhooks.receive(provider, WebhookRequests.headers(request), WebhookRequests.body(body));
        return new SupportAck(true, ack.status());
    }

    @Operation(summary = "外部客服工具事件回调（按连接验签；code 不区分大小写）")
    @PostMapping(path = "/webhooks/support/{code:[A-Za-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}")
    SupportAck receiveForConnection(
            @PathVariable String code,
            @PathVariable String connectionId,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        SupportWebhookApi.WebhookAck ack =
                webhooks.receive(code, connectionId, WebhookRequests.headers(request), WebhookRequests.body(body));
        return new SupportAck(true, ack.status());
    }
}
