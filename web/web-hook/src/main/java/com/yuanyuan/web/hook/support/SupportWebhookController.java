package com.yuanyuan.web.hook.support;

import com.yuanyuan.channel.open.api.SupportWebhookApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 外部客服工具 webhook（API 与鉴权规范 §10“/webhooks/{渠道}”；变更 iteration-3 #20）：原始字节请求体与小写请求头原样交给 channel-open
 * SupportWebhookApi（验签 → 收件箱 → ChannelTicketEvent），据结果快速回 2xx；验签失败（CHANNEL_OPEN_SIGNATURE_INVALID）与未配置的工具
 * （CHANNEL_OPEN_PROVIDER_UNKNOWN）映射为 400。不编排业务、不读写表。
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
                webhooks.receive(provider, headers(request), body == null ? new byte[0] : body);
        return new SupportAck(true, ack.status());
    }

    static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> h = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            h.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return h;
    }
}
