package com.yuanyuan.web.open.listing;

import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingSkillPackApi;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import com.yuanyuan.web.open.auth.ApiKeyInterceptor;
import com.yuanyuan.web.open.auth.OpenAccess;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 发品 MCP 服务（设计“三种接入形态 / MCP 服务”：…/mcp，Streamable HTTP，与开放接口同一实现，一期 API Key 鉴权）。
 *
 * <p>按 MCP 规范（2025-06-18 / 2025-11-25 的 Streamable HTTP）手写无状态子集（变更 iteration-5 #60）：
 * <ul>
 *   <li>POST 一条 JSON-RPC 消息：请求返回一个 application/json 响应；通知与客户端响应返回 202 无正文；不发 Mcp-Session-Id（多实例无粘性会话，
 *       每个请求独立鉴权）；不支持批量（数组返回 -32600）</li>
 *   <li>GET（服务端推送流）与 DELETE（结束会话）返回 405：只有工具，没有服务端主动消息</li>
 *   <li>方法：initialize（版本协商）、ping、tools/list、tools/call；其余 -32601</li>
 *   <li>请求头 MCP-Protocol-Version 存在且不受支持时 400；带 Origin 头时必须在允许列表内（防 DNS rebinding），服务端到服务端调用不带 Origin 放行</li>
 * </ul>
 * 鉴权：与 /open/** 同一个 {@link ApiKeyInterceptor}（Authorization: Bearer），任一 listing scope 即可连接，工具再逐个判 scope；
 * 每 Key 每分钟限流同开放接口，validate / submit / upload 的业务限频在 {@link ListingOpenService}。
 */
@Hidden
@RestController
@OpenAccess(scopes = {ListingProtocolApi.SCOPE_READ, ListingProtocolApi.SCOPE_WRITE})
class ListingMcpController {

    static final String PATH = "/mcp";
    static final String LATEST = "2025-11-25";
    static final List<String> SUPPORTED = List.of("2025-11-25", "2025-06-18", "2025-03-26");

    private static final Logger log = LoggerFactory.getLogger(ListingMcpController.class);

    private final ListingMcpTools tools;
    private final ListingSkillPackApi skills;
    private final JsonMapper json;
    private final Set<String> allowedOrigins;

    ListingMcpController(
            ListingMcpTools tools,
            ListingSkillPackApi skills,
            JsonMapper json,
            @Value("${shop.open.public-base-url:}") String publicBaseUrl,
            @Value("${shop.open.mcp.allowed-origins:}") String allowedOrigins) {
        this.tools = tools;
        this.skills = skills;
        this.json = json;
        this.allowedOrigins = Arrays.stream((allowedOrigins + "," + origin(publicBaseUrl)).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    @GetMapping(PATH)
    ResponseEntity<Void> stream() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, "POST")
                .build();
    }

    @DeleteMapping(PATH)
    ResponseEntity<Void> endSession() {
        return stream();
    }

    @PostMapping(value = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> post(
            @RequestBody(required = false) String body,
            @RequestHeader(value = "MCP-Protocol-Version", required = false) String protocolVersion,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
            HttpServletRequest http) {
        if (origin != null && !allowedOrigins.contains(origin)) {
            log.warn("mcp request from disallowed origin rejected");
            return json(HttpStatus.FORBIDDEN, error(null, -32600, "Origin not allowed"));
        }
        if (protocolVersion != null && !SUPPORTED.contains(protocolVersion)) {
            return json(
                    HttpStatus.BAD_REQUEST,
                    error(null, -32600, "Unsupported MCP-Protocol-Version: " + protocolVersion));
        }
        JsonNode msg;
        try {
            msg = body == null || body.isBlank() ? null : json.readTree(body);
        } catch (JacksonException e) {
            return json(HttpStatus.BAD_REQUEST, error(null, -32700, "Parse error"));
        }
        if (msg == null || !msg.isObject()) {
            return json(HttpStatus.BAD_REQUEST, error(null, -32600, "Expected one JSON-RPC message object"));
        }
        JsonNode id = msg.get("id");
        JsonNode method = msg.get("method");
        if (method == null || !method.isString()) {
            // 客户端发来的响应（result / error）：本服务不发请求，接收即可
            return msg.has("result") || msg.has("error")
                    ? ResponseEntity.accepted().build()
                    : json(HttpStatus.BAD_REQUEST, error(id, -32600, "Invalid request"));
        }
        if (id == null || id.isNull()) {
            return ResponseEntity.accepted().build(); // 通知（notifications/initialized、cancelled 等）
        }
        if (!id.isString() && !id.isIntegralNumber()) {
            return json(HttpStatus.BAD_REQUEST, error(null, -32600, "id must be a string or an integer"));
        }
        JsonNode params = msg.get("params");
        ApiKeyPrincipal principal = ApiKeyInterceptor.principal(http);
        return switch (method.asString()) {
            case "initialize" -> json(HttpStatus.OK, result(id, initialize(params)));
            case "ping" -> json(HttpStatus.OK, result(id, json.createObjectNode()));
            case "tools/list" -> {
                ObjectNode r = json.createObjectNode();
                r.set("tools", json.valueToTree(tools.descriptors()));
                yield json(HttpStatus.OK, result(id, r));
            }
            case "tools/call" -> {
                String name = params == null || params.get("name") == null
                        ? null
                        : params.get("name").asString();
                try {
                    yield json(
                            HttpStatus.OK,
                            result(id, tools.call(principal, name, params == null ? null : params.get("arguments"))));
                } catch (ListingMcpTools.InvalidParams e) {
                    yield json(HttpStatus.OK, error(id, -32602, e.getMessage()));
                }
            }
            default -> json(HttpStatus.OK, error(id, -32601, "Method not found: " + method.asString()));
        };
    }

    private ObjectNode initialize(JsonNode params) {
        String requested = params == null || params.get("protocolVersion") == null
                ? null
                : params.get("protocolVersion").asString();
        ObjectNode r = json.createObjectNode();
        r.put("protocolVersion", requested != null && SUPPORTED.contains(requested) ? requested : LATEST);
        r.putObject("capabilities").putObject("tools").put("listChanged", false);
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", "listing-publisher");
        info.put("title", "Marketplace listing publisher");
        info.put("version", skills.currentVersion());
        r.set("serverInfo", json.valueToTree(info));
        r.put(
                "instructions",
                "Publish products by writing Listing Markdown (listing-md/v1): search_categories, get_listing_spec,"
                        + " fill the template, upload_listing_image for local photos, validate_listing until no ERROR,"
                        + " submit_listing, then get_listing_status at most once a minute. Never put price, stock or"
                        + " delivery promises in the document.");
        return r;
    }

    private ObjectNode result(JsonNode id, JsonNode result) {
        ObjectNode o = json.createObjectNode();
        o.put("jsonrpc", "2.0");
        o.set("id", id);
        o.set("result", result);
        return o;
    }

    private ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode o = json.createObjectNode();
        o.put("jsonrpc", "2.0");
        if (id == null) {
            o.putNull("id");
        } else {
            o.set("id", id);
        }
        o.putObject("error").put("code", code).put("message", message);
        return o;
    }

    private ResponseEntity<String> json(HttpStatus status, JsonNode body) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(body));
    }

    static String origin(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "";
        }
        try {
            URI u = URI.create(baseUrl.trim());
            return u.getScheme() + "://" + u.getRawAuthority();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
