package com.yuanyuan.web.hook.logistics;

import com.yuanyuan.channel.logistics.api.InstantWebhookApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 即时配送服务商推送（中国站，cn-#170）：原样转交 {@link InstantWebhookApi}，按服务商要求的正文应答；验签失败 400。 */
@Tag(name = "webhook-logistics")
@RestController
class InstantWebhookController {

    private final InstantWebhookApi webhooks;

    InstantWebhookController(InstantWebhookApi webhooks) {
        this.webhooks = webhooks;
    }

    @Operation(summary = "即时配送服务商事件回调（按连接验签；快递鸟回 JSON 应答，cn-#170）")
    @PostMapping(path = "/webhooks/instant/{code:[a-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}")
    ResponseEntity<?> receive(
            @PathVariable String code,
            @PathVariable String connectionId,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        return LogisticsWebhookController.reply(
                webhooks.receive(code, connectionId, WebhookRequests.headers(request), WebhookRequests.body(body)));
    }
}
