package com.yuanyuan.web.open.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.ImageUploadTicket;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import com.yuanyuan.web.open.auth.OpenError;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 发品 MCP 工具（设计“三种接入形态 / MCP 服务”）：与开放接口同一实现（{@link ListingOpenService}，clientType = MCP），
 * 只做参数与结果的协议转换。每个工具单独判 scope（写工具 listing:write；查询 listing:read 或 write；类目与规范只需有效 Key）。
 *
 * <p>结果：{@code structuredContent} 为 JSON 对象，{@code content} 带同一份 JSON 文本（兼容不读结构化结果的客户端）。业务错误（校验不过、
 * scope 不足、限频、单号不存在）返回 {@code isError = true} 的工具结果，structuredContent = {code, message, details}，让 Agent 能读到并修正；
 * 参数缺失或工具不存在是协议错误（JSON-RPC -32602），由调用方抛 {@link InvalidParams}。
 */
@Component
class ListingMcpTools {

    private static final Logger log = LoggerFactory.getLogger(ListingMcpTools.class);
    private static final List<String> WRITE = List.of(ListingProtocolApi.SCOPE_WRITE);
    private static final List<String> READ = List.of(ListingProtocolApi.SCOPE_READ, ListingProtocolApi.SCOPE_WRITE);

    /** 参数不合法（JSON-RPC -32602）。message 为英文协议文本。 */
    static final class InvalidParams extends RuntimeException {
        InvalidParams(String message) {
            super(message);
        }
    }

    record Tool(
            String name,
            String title,
            String description,
            Map<String, Object> inputSchema,
            boolean readOnly,
            List<String> scopes,
            BiFunction<ApiKeyPrincipal, JsonNode, Object> handler) {}

    private final ListingOpenService service;
    private final ShopMessages messages;
    private final JsonMapper json;
    private final Map<String, Tool> tools = new LinkedHashMap<>();

    ListingMcpTools(ListingOpenService service, ShopMessages messages, JsonMapper json) {
        this.service = service;
        this.messages = messages;
        this.json = json;
        register();
    }

    List<Tool> list() {
        return List.copyOf(tools.values());
    }

    /** tools/list 的条目：name、title、description、inputSchema、annotations。 */
    List<Map<String, Object>> descriptors() {
        return tools.values().stream()
                .map(t -> {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("name", t.name());
                    d.put("title", t.title());
                    d.put("description", t.description());
                    d.put("inputSchema", t.inputSchema());
                    d.put(
                            "annotations",
                            Map.of(
                                    "title",
                                    t.title(),
                                    "readOnlyHint",
                                    t.readOnly(),
                                    "destructiveHint",
                                    false,
                                    "openWorldHint",
                                    false));
                    return d;
                })
                .toList();
    }

    /**
     * tools/call。
     *
     * @throws InvalidParams 工具不存在或参数不合法
     */
    ObjectNode call(ApiKeyPrincipal principal, String name, JsonNode arguments) {
        Tool t = name == null ? null : tools.get(name);
        if (t == null) {
            throw new InvalidParams("Unknown tool: " + name);
        }
        JsonNode args = arguments == null || arguments.isNull() ? json.createObjectNode() : arguments;
        if (!args.isObject()) {
            throw new InvalidParams("arguments must be an object");
        }
        try {
            if (!t.scopes().isEmpty() && t.scopes().stream().noneMatch(principal.scopes()::contains)) {
                throw new BizException(
                        OpenError.OPEN_SCOPE_MISSING,
                        OpenError.OPEN_SCOPE_MISSING.defaultMessage(),
                        Map.of("requiredScopes", t.scopes()));
            }
            Object result = t.handler().apply(principal, args);
            return success(result);
        } catch (BizException e) {
            log.info("mcp tool {} key={} -> {}", name, principal.prefix(), e.code());
            return failure(e);
        }
    }

    private ObjectNode success(Object result) {
        JsonNode structured = json.valueToTree(result);
        ObjectNode out = json.createObjectNode();
        out.putArray("content").addObject().put("type", "text").put("text", json.writeValueAsString(structured));
        out.set("structuredContent", structured);
        out.put("isError", false);
        return out;
    }

    private ObjectNode failure(BizException e) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", e.code());
        err.put("message", messages.text(e, Locale.US));
        if (!e.details().isEmpty()) {
            err.put("details", e.details());
        }
        JsonNode structured = json.valueToTree(err);
        ObjectNode out = json.createObjectNode();
        out.putArray("content").addObject().put("type", "text").put("text", json.writeValueAsString(structured));
        out.set("structuredContent", structured);
        out.put("isError", true);
        return out;
    }

    // ---------------------------------------------------------------- 工具定义

    private void register() {
        add(searchCategoriesTool());
        add(getListingSpecTool());
        add(validateListingTool());
        add(submitListingTool());
        add(getListingStatusTool());
        add(listListingSubmissionsTool());
        add(withdrawListingTool());
        add(uploadListingImageTool());
    }

    /** MCP 工具 search_categories。 */
    private Tool searchCategoriesTool() {
        return new Tool(
                "search_categories",
                "Search listing categories",
                "Find leaf categories you can list products in, best matches first (same leaf name ignoring"
                        + " singular/plural, then leaf names containing the word, then path matches).",
                schema(
                        Map.of(
                                "query", prop("string", "Category name keyword, e.g. keyboard"),
                                "limit", intProp("Max results, default 10, max 50", 1, 50)),
                        List.of("query")),
                true,
                List.of(),
                (p, a) -> Map.of("categories", service.categories(text(a, "query", true), integer(a, "limit", 10))));
    }

    /** MCP 工具 get_listing_spec。 */
    private Tool getListingSpecTool() {
        return new Tool(
                "get_listing_spec",
                "Get the listing spec of a category",
                "Return the category's Listing Markdown template, example (fictional values), field table, front-matter"
                        + " JSON Schema and etag. Use etag as categorySpecEtag. Pass ifNoneMatch with a cached etag to"
                        + " get {notModified: true} when unchanged.",
                schema(
                        Map.of(
                                "categoryId", idProp("Leaf category id (19-digit number as a string)"),
                                "ifNoneMatch", prop("string", "The etag of a spec you already have")),
                        List.of("categoryId")),
                true,
                List.of(),
                (p, a) -> {
                    String etag = text(a, "ifNoneMatch", false);
                    ListingProtocolApi.ListingSpec s = service.spec(
                            id(a, "categoryId"), etag == null ? null : "\"" + etag.replace("\"", "") + "\"");
                    if (s.notModified()) {
                        return Map.of("notModified", true, "etag", s.etag() == null ? etag : s.etag());
                    }
                    return OpenListingViews.SpecView.of(s);
                });
    }

    /** MCP 工具 validate_listing。 */
    private Tool validateListingTool() {
        return new Tool(
                "validate_listing",
                "Validate a listing (dry run)",
                "Validate a Listing Markdown document (listing-md/v1) without submitting it. Returns passed and issues"
                        + " located by front-matter path or section with line numbers. Fix every ERROR before"
                        + " submit_listing.",
                schema(Map.of("markdown", prop("string", "The whole Listing Markdown document")), List.of("markdown")),
                true,
                WRITE,
                (p, a) -> service.validate(p, ClientType.MCP, text(a, "markdown", true)));
    }

    /** MCP 工具 submit_listing。 */
    private Tool submitListingTool() {
        return new Tool(
                "submit_listing",
                "Submit a listing",
                "Submit a Listing Markdown document. Same externalRef + revision with the same content is a retry and"
                        + " returns the first result. Status VALIDATION_FAILED means fix the issues and submit revision"
                        + " + 1. Keep submissionNo for get_listing_status.",
                schema(
                        Map.of(
                                "markdown", prop("string", "The whole Listing Markdown document"),
                                "idempotencyKey",
                                        prop(
                                                "string",
                                                "Optional UUID; retries within 24 hours return the first result")),
                        List.of("markdown")),
                false,
                WRITE,
                (p, a) ->
                        service.submit(p, ClientType.MCP, text(a, "markdown", true), text(a, "idempotencyKey", false)));
    }

    /** MCP 工具 get_listing_status。 */
    private Tool getListingStatusTool() {
        return new Tool(
                "get_listing_status",
                "Get submission status",
                "Return a submission's status (IN_REVIEW, APPROVED, PUBLISHED, VALIDATION_FAILED, REJECTED, WITHDRAWN,"
                        + " SUPERSEDED), issues and offer ids. Check at most once a minute.",
                schema(
                        Map.of("submissionNo", prop("string", "submissionNo returned by submit_listing")),
                        List.of("submissionNo")),
                true,
                READ,
                (p, a) -> service.get(p, ClientType.MCP, text(a, "submissionNo", true)));
    }

    /** MCP 工具 list_listing_submissions。 */
    private Tool listListingSubmissionsTool() {
        return new Tool(
                "list_listing_submissions",
                "List submissions",
                "List your submissions, newest first, optionally filtered by externalRef and status.",
                schema(
                        Map.of(
                                "externalRef", prop("string", "Your externalRef"),
                                "status", enumProp(SubmissionStatus.class, "Submission status"),
                                "page", intProp("Page number, default 1", 1, 10_000),
                                "size", intProp("Page size, default 20, max 100", 1, 100)),
                        List.of()),
                true,
                READ,
                (p, a) -> {
                    PageResult<OpenListingViews.SubmissionView> page = service.list(
                            p,
                            ClientType.MCP,
                            text(a, "externalRef", false),
                            enumValue(a, "status", SubmissionStatus.class),
                            null,
                            null,
                            integer(a, "page", 1),
                            integer(a, "size", 20));
                    return page;
                });
    }

    /** MCP 工具 withdraw_listing。 */
    private Tool withdrawListingTool() {
        return new Tool(
                "withdraw_listing",
                "Withdraw a submission",
                "Withdraw a submission that is IN_REVIEW. To change a listing in review, submit revision + 1 instead.",
                schema(Map.of("submissionNo", prop("string", "submissionNo to withdraw")), List.of("submissionNo")),
                false,
                WRITE,
                (p, a) -> service.withdraw(p, ClientType.MCP, text(a, "submissionNo", true), null));
    }

    /** MCP 工具 upload_listing_image。 */
    private Tool uploadListingImageTool() {
        return new Tool(
                "upload_listing_image",
                "Get an image upload URL",
                "Get a presigned URL to upload one product image (JPEG, PNG or WebP, max 10 MB, valid 15 minutes)."
                        + " PUT the file bytes to uploadUrl with exactly the returned headers, then reference it in the"
                        + " document as images[].uploadId.",
                schema(
                        Map.of(
                                "contentType",
                                        Map.of(
                                                "type", "string",
                                                "enum", List.of("image/jpeg", "image/png", "image/webp"),
                                                "description", "MIME type of the file"),
                                "contentLength", intProp("File size in bytes", 1, 10 * 1024 * 1024)),
                        List.of("contentType", "contentLength")),
                false,
                WRITE,
                (p, a) -> {
                    ImageUploadTicket t = service.upload(
                            p, ClientType.MCP, text(a, "contentType", true), integer(a, "contentLength", 0));
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("uploadId", t.uploadId());
                    v.put("uploadUrl", t.uploadUrl());
                    v.put("method", "PUT");
                    v.put(
                            "headers",
                            Map.of(
                                    "Content-Type",
                                    t.contentType(),
                                    "Content-Length",
                                    String.valueOf(t.contentLength())));
                    v.put("expiresAt", t.expiresAt());
                    return v;
                });
    }

    private void add(Tool t) {
        tools.put(t.name(), t);
    }

    // ---------------------------------------------------------------- Schema 与参数

    static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", properties);
        s.put("required", required);
        s.put("additionalProperties", false);
        return s;
    }

    static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    static Map<String, Object> idProp(String description) {
        return Map.of("type", "string", "pattern", "^[0-9]{1,19}$", "description", description);
    }

    static Map<String, Object> intProp(String description, int min, int max) {
        return Map.of("type", "integer", "minimum", min, "maximum", max, "description", description);
    }

    static <E extends Enum<E>> Map<String, Object> enumProp(Class<E> type, String description) {
        return Map.of(
                "type",
                "string",
                "enum",
                java.util.Arrays.stream(type.getEnumConstants()).map(Enum::name).toList(),
                "description",
                description);
    }

    private static String text(JsonNode a, String field, boolean required) {
        JsonNode n = a.get(field);
        if (n == null || n.isNull()) {
            if (required) {
                throw new InvalidParams("Missing required argument: " + field);
            }
            return null;
        }
        if (!n.isString()) {
            throw new InvalidParams("Argument " + field + " must be a string");
        }
        return n.asString();
    }

    private static int integer(JsonNode a, String field, int defaultValue) {
        JsonNode n = a.get(field);
        if (n == null || n.isNull()) {
            return defaultValue;
        }
        if (n.isIntegralNumber() && n.canConvertToInt()) {
            return n.asInt();
        }
        if (n.isString() && n.asString().matches("\\d{1,9}")) {
            return Integer.parseInt(n.asString());
        }
        throw new InvalidParams("Argument " + field + " must be an integer");
    }

    /** 19 位 id：字符串（推荐）或整数。 */
    private static long id(JsonNode a, String field) {
        JsonNode n = a.get(field);
        if (n != null && n.isIntegralNumber() && n.canConvertToLong()) {
            return n.asLong();
        }
        String s = text(a, field, true);
        if (!s.matches("\\d{1,19}")) {
            throw new InvalidParams("Argument " + field + " must be a numeric id string");
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new InvalidParams("Argument " + field + " is out of range");
        }
    }

    private static <E extends Enum<E>> E enumValue(JsonNode a, String field, Class<E> type) {
        String s = text(a, field, false);
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new InvalidParams("Argument " + field + " has an unknown value: " + s);
        }
    }
}
