package com.yuanyuan.web.hook.logistics;

import com.yuanyuan.channel.logistics.api.LogisticsWebhookApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 物流供应商 webhook（履约“服务接口”：POST /webhooks/logistics/{provider}；变更 iteration-3 #13）：原样转交 LogisticsWebhookApi
 * （验签 → 收件箱 → 发布 ChannelTrackingEvent 等），尽快回 2xx（EasyPost 要求 7 秒内）；验签失败映射为 400，未知 provider 400。
 * 请求体按原始字节读取（验签需要逐字节原文）；不编排业务、不读写表。
 */
@Tag(name = "webhook-logistics")
@RestController
class LogisticsWebhookController {

    private final LogisticsWebhookApi webhooks;

    LogisticsWebhookController(LogisticsWebhookApi webhooks) {
        this.webhooks = webhooks;
    }

    record Ack(boolean received, String status) {}

    @Operation(summary = "物流供应商事件回调（EasyPost：X-Hmac-Signature 验签）")
    @PostMapping(path = "/webhooks/logistics/{provider}")
    Ack receive(@PathVariable String provider, @RequestBody(required = false) byte[] body, HttpServletRequest request) {
        LogisticsWebhookApi.WebhookAck ack = webhooks.receive(
                provider.toLowerCase(Locale.ROOT), WebhookRequests.headers(request), WebhookRequests.body(body));
        return new Ack(true, ack.status());
    }
}
