package com.yuanyuan.web.hook.logistics;

import com.yuanyuan.channel.logistics.api.LogisticsWebhookApi;
import com.yuanyuan.web.hook.WebhookRequests;
import io.opentelemetry.api.trace.Span;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 物流供应商 webhook（履约“服务接口”：POST /webhooks/logistics/{provider}；变更 iteration-3 #13）：原样转交 LogisticsWebhookApi
 * （验签 → 收件箱 → 发布 ChannelTrackingEvent 等），尽快回 2xx（EasyPost 要求 7 秒内）；验签失败映射为 400，未知 provider 400。
 * 请求体按原始字节读取（验签需要逐字节原文）；不编排业务、不读写表。
 *
 * <p>平台 SPI 计划 M3：新增统一入口 {@code /webhooks/logistics/{code}/{connectionId}}（SPI 规范页「Webhook」，用该连接的密钥验签）；旧路径是默认连接的别名，
 * 保留不删（外部后台登记新路径属于上线前配置，W5-9）。两条路径的收件箱去重键相同。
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
    ResponseEntity<?> receive(
            @PathVariable String provider, @RequestBody(required = false) byte[] body, HttpServletRequest request) {
        LogisticsWebhookApi.WebhookAck ack =
                webhooks.receive(provider.toLowerCase(Locale.ROOT), headers(request), WebhookRequests.body(body));
        return reply(ack);
    }

    @Operation(summary = "物流供应商事件回调（统一入口：按连接验签；快递鸟推送回 JSON 应答，cn-#33）")
    @PostMapping(path = "/webhooks/logistics/{code:[a-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}")
    ResponseEntity<?> receive(
            @PathVariable String code,
            @PathVariable String connectionId,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        LogisticsWebhookApi.WebhookAck ack =
                webhooks.receive(code, connectionId, headers(request), WebhookRequests.body(body));
        return reply(ack);
    }

    /** 顺丰路由推送没有签名：地址最后一段是不可猜的密钥，转交接入包核对（cn-#126）；网关对这条路径不记访问日志，链路里的路径也去掉密钥。 */
    @Operation(summary = "物流供应商事件回调（推送没有签名的供应商：地址带密钥，顺丰，cn-#126）")
    @PostMapping(
            path =
                    "/webhooks/logistics/{code:[a-z0-9-]{1,32}}/{connectionId:[A-Za-z0-9._-]{1,64}}/{token:[A-Za-z0-9_-]{24,128}}")
    ResponseEntity<?> receive(
            @PathVariable String code,
            @PathVariable String connectionId,
            @PathVariable String token,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        // OpenTelemetry agent 把完整路径写进当前 span 的 url.path，这里覆盖掉
        Span.current().setAttribute("url.path", "/webhooks/logistics/" + code + "/" + connectionId + "/***");
        Map<String, String> headers = headers(request);
        headers.put(LogisticsWebhookApi.PATH_TOKEN_HEADER, token);
        return reply(webhooks.receive(code, connectionId, headers, WebhookRequests.body(body)));
    }

    /** 密钥只认地址里的，请求自己带的同名头丢弃。 */
    private static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> headers = WebhookRequests.headers(request);
        headers.remove(LogisticsWebhookApi.PATH_TOKEN_HEADER);
        return headers;
    }

    /** 供应商要求特定应答正文时原样回（快递鸟 JSON，cn-#33；重复与忽略也回），否则回平台的 JSON 回执。 */
    static ResponseEntity<?> reply(LogisticsWebhookApi.WebhookAck ack) {
        if (ack.responseBody() != null) {
            MediaType type = ack.responseContentType() == null
                    ? MediaType.TEXT_PLAIN
                    : MediaType.parseMediaType(ack.responseContentType());
            return ResponseEntity.ok().contentType(type).body(ack.responseBody());
        }
        return ResponseEntity.ok(new Ack(true, ack.status()));
    }
}
