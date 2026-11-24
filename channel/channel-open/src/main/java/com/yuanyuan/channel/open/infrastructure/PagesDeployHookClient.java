package com.yuanyuan.channel.open.infrastructure;

import com.yuanyuan.channel.open.api.SiteDeployApi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cloudflare Pages deploy hook（POST 空体，连接 2 秒、总 5 秒，不跟随重定向）。地址等同密钥：自己建 JDK 客户端
 * （Spring 的 RestClient 会把地址写进观测指标与 ResourceAccessException），日志只写站点名与错误类别，异常不外抛。
 */
class PagesDeployHookClient implements SiteDeployApi {

    private static final Logger log = LoggerFactory.getLogger(PagesDeployHookClient.class);
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost");

    private final URI hook;
    private final Duration timeout;
    private final HttpClient http;

    PagesDeployHookClient(String voyageseekHook, Duration connectTimeout, Duration timeout) {
        this.hook = parse(voyageseekHook);
        this.timeout = timeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public boolean configured(String site) {
        return VOYAGESEEK.equals(site) && hook != null;
    }

    @Override
    public DeployTriggerResult trigger(String site) {
        if (!VOYAGESEEK.equals(site)) {
            return new DeployTriggerResult(false, "unknown-site");
        }
        if (hook == null) {
            return new DeployTriggerResult(false, "not-configured");
        }
        DeployTriggerResult result = post();
        if (result.accepted()) {
            log.info("站点 {} 构建已触发", VOYAGESEEK);
        } else {
            log.warn("站点 {} 构建触发失败：{}", VOYAGESEEK, result.detail());
        }
        return result;
    }

    private DeployTriggerResult post() {
        HttpRequest request = HttpRequest.newBuilder(hook)
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        // 请求超时只管到响应头；响应体卡住由 get 的时限兜底
        CompletableFuture<HttpResponse<Void>> call = http.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        try {
            HttpResponse<Void> r = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return r.statusCode() / 100 == 2
                    ? new DeployTriggerResult(true, "ok")
                    : new DeployTriggerResult(false, "http-" + r.statusCode());
        } catch (TimeoutException e) {
            call.cancel(true);
            return new DeployTriggerResult(false, "timeout");
        } catch (ExecutionException e) {
            return new DeployTriggerResult(
                    false, e.getCause() instanceof HttpTimeoutException ? "timeout" : "unreachable");
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return new DeployTriggerResult(false, "interrupted");
        }
    }

    /** 只收 https（本机回环允许 http，测试用）；不合格按没配处理，日志不写地址，解析异常也不外抛（消息里有原文）。 */
    private static URI parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI u = URI.create(raw.strip());
            boolean ok = u.getHost() != null
                    && ("https".equals(u.getScheme())
                            || ("http".equals(u.getScheme()) && LOOPBACK.contains(u.getHost())));
            if (ok) {
                return u;
            }
        } catch (IllegalArgumentException e) {
            // 落到下面的告警
        }
        log.warn("shop.channel.site-deploy.hooks.voyageseek 不是合法的 https 地址，站点构建触发不可用");
        return null;
    }
}
