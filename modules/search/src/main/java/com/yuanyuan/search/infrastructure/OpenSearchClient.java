package com.yuanyuan.search.infrastructure;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * OpenSearch REST 访问（搜索模块自有的索引存储）。不引入 opensearch-java：它的 JSON 映射依赖 Jackson 2 或 JSON-B，
 * 而本仓库用 Jackson 3；这里只用到索引、bulk、查询与别名几个 REST 接口。
 *
 * <p>超时按“非功能与安全基线”§4：查询 1 秒、不重试；写入与运维（bulk、建索引、切别名）用较长超时。
 * 不抛出 HTTP 状态异常，调用方按 {@link Response#status()} 判断；连接失败抛 {@link OpenSearchUnavailableException}。
 */
public class OpenSearchClient {

    private final RestClient fast;
    private final RestClient slow;
    private final JsonMapper json;

    public OpenSearchClient(String baseUrl, Duration queryTimeout, Duration writeTimeout, JsonMapper json) {
        this.fast = client(baseUrl, queryTimeout);
        this.slow = client(baseUrl, writeTimeout);
        this.json = json;
    }

    private static RestClient client(String baseUrl, Duration readTimeout) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultStatusHandler(status -> true, (req, res) -> {})
                .build();
    }

    public record Response(int status, JsonNode body) {
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    /** 查询类请求（1 秒超时）。 */
    public Response query(HttpMethod method, String path, Object body) {
        return send(fast, method, path, body, MediaType.APPLICATION_JSON);
    }

    /** 写入与运维请求（长超时）。 */
    public Response write(HttpMethod method, String path, Object body) {
        return send(slow, method, path, body, MediaType.APPLICATION_JSON);
    }

    /** bulk：body 为 NDJSON 文本。 */
    public Response bulk(String ndjson) {
        return send(slow, HttpMethod.POST, "/_bulk", ndjson, MediaType.parseMediaType("application/x-ndjson"));
    }

    /** _msearch（查询超时）：body 为 NDJSON 文本。 */
    public Response msearch(String ndjson) {
        return send(fast, HttpMethod.POST, "/_msearch", ndjson, MediaType.parseMediaType("application/x-ndjson"));
    }

    private Response send(RestClient client, HttpMethod method, String path, Object body, MediaType type) {
        try {
            RestClient.RequestBodySpec spec = client.method(method).uri(path);
            if (body != null) {
                String text = body instanceof String s ? s : json.writeValueAsString(body);
                spec.contentType(type).body(text.getBytes(StandardCharsets.UTF_8));
            }
            return spec.exchange((req, res) -> {
                byte[] bytes = res.getBody().readAllBytes();
                JsonNode node = bytes.length == 0 ? MissingNode.getInstance() : json.readTree(bytes);
                return new Response(res.getStatusCode().value(), node);
            });
        } catch (OpenSearchUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new OpenSearchUnavailableException(method + " " + path + " failed: " + e.getMessage(), e);
        }
    }

    public JsonMapper json() {
        return json;
    }

    /** OpenSearch 不可达或超时。 */
    public static class OpenSearchUnavailableException extends RuntimeException {
        public OpenSearchUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }

        public OpenSearchUnavailableException(String message) {
            super(message);
        }
    }
}
