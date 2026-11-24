package com.yuanyuan.b2b.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 读自家站点的 /build-info.json，看线上是哪个快照版本（带防缓存参数）。读不到或格式不对一律按“未知”。 */
public class SiteBuildInfoClient {

    private static final Logger log = LoggerFactory.getLogger(SiteBuildInfoClient.class);
    private static final int MAX_BODY = 64 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String base;
    private final Duration timeout;
    private final HttpClient http;

    SiteBuildInfoClient(String siteUrl, Duration timeout) {
        this.base = normalize(siteUrl);
        this.timeout = timeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public boolean configured() {
        return base != null;
    }

    public Optional<String> catalogVersion() {
        if (base == null) {
            return Optional.empty();
        }
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(base + "/build-info.json?t=" + System.currentTimeMillis()))
                .timeout(timeout)
                .header("Cache-Control", "no-cache")
                .GET()
                .build();
        // 请求超时只管到响应头；响应体卡住由 get 的时限兜底
        CompletableFuture<HttpResponse<byte[]>> call = http.sendAsync(
                request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_BODY));
        try {
            HttpResponse<byte[]> r = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (r.statusCode() != 200) {
                log.info("站点 build-info 返回 {}", r.statusCode());
                return Optional.empty();
            }
            JsonNode v = JSON.readTree(r.body()).get("catalogVersion");
            return v != null && v.isString() ? Optional.of(v.asString()) : Optional.empty();
        } catch (ExecutionException | TimeoutException | JacksonException e) {
            call.cancel(true);
            log.info("站点 build-info 读取失败：{}", e.getClass().getSimpleName());
            return Optional.empty();
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private static String normalize(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI u = URI.create(url.strip());
            if (u.getHost() == null || !Set.of("http", "https").contains(String.valueOf(u.getScheme()))) {
                return null;
            }
            String s = u.toString();
            return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
