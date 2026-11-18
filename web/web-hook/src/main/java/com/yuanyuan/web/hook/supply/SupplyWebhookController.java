package com.yuanyuan.web.hook.supply;

import com.yuanyuan.supply.api.SupplyInboxApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 货源供应商 webhook 的统一入口（平台 SPI 计划 S3；评审页 B2：{@code /webhooks/<能力>/<提供方>/<连接>}）：取原始字节与请求头交给供应链
 * 收件箱（接入包验签 → 先写收件箱 → 应答），应答体是接入包要求的内容。验签失败 401、供应链未开通或连接不存在 404、接入包暂不可用 503。
 * 不走会话与 CSRF；不编排业务、不读写表。
 */
@Tag(name = "webhook-supply")
@RestController
class SupplyWebhookController {

    private final SupplyInboxApi inbox;

    SupplyWebhookController(SupplyInboxApi inbox) {
        this.inbox = inbox;
    }

    @Operation(summary = "货源供应商事件回调（按连接验签）")
    @PostMapping(path = "/webhooks/supply/{providerCode:[a-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}")
    ResponseEntity<byte[]> receive(
            @PathVariable String providerCode,
            @PathVariable String connectionId,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        SupplyInboxApi.InboxAck ack =
                inbox.receive(providerCode, connectionId, WebhookRequests.headers(request), WebhookRequests.body(body));
        byte[] out = ack.body() == null ? new byte[0] : ack.body();
        boolean json = out.length > 0 && (out[0] == '{' || out[0] == '[');
        return ResponseEntity.ok()
                .contentType(json ? MediaType.APPLICATION_JSON : MediaType.TEXT_PLAIN)
                .body(out);
    }
}
