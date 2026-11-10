package com.yuanyuan.web.buyer.site;

import com.yuanyuan.events.search.CmsPagePublished;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 帮助页与政策页发布即失效（买家端前端架构；变更 iteration-5 #526，取代 #245 的“无通道、靠 60 秒过期”）：收到 CmsPagePublished 调 buyer-web 带密钥的内部接口。
 * 失败只记指标与日志、不抛出：buyer-web 的缓存有 60 秒兜底，没必要让事件反复补投。未配置地址或密钥时不调用（本机开发、测试）。
 * 定时生效的版本到点还会收到一次事件（search.cms-effective-sweep）。buyer-web 多实例时只有被负载均衡选中的那个实例失效，其余靠 60 秒兜底。
 */
@Component
class BuyerCacheRevalidator {

    private static final Logger log = LoggerFactory.getLogger(BuyerCacheRevalidator.class);
    static final String SECRET_HEADER = "x-revalidate-secret";
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final String url;
    private final String secret;
    private final RestClient client;
    private final ObjectProvider<MeterRegistry> meters;

    BuyerCacheRevalidator(
            @Value("${shop.buyer-web.internal-url:}") String baseUrl,
            @Value("${shop.buyer-web.revalidate-secret:}") String secret,
            ObjectProvider<MeterRegistry> meters) {
        this.url =
                baseUrl == null || baseUrl.isBlank() ? "" : baseUrl.replaceAll("/+$", "") + "/api/internal/revalidate";
        this.secret = secret == null ? "" : secret;
        this.meters = meters;
        // 必须 HTTP/1.1：JDK HttpClient 默认 HTTP_2，对明文 http 会发 h2c 升级（Upgrade: h2c），buyer-web（Next.js）收到即断连，
        // 失效从未成功（验证修复 iteration-5 #590）。同 search 的 OpenSearchClient
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(TIMEOUT)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(TIMEOUT);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    static List<String> tagsFor(String slug) {
        // 不区分类型：slug 全局唯一，多失效一个不存在的标签没有代价
        return List.of("cms:help", "cms:help:" + slug, "cms:policy:" + slug);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CmsPagePublished e) {
        if (url.isEmpty() || secret.isEmpty()) {
            return;
        }
        // 定时版本发布那一刻新内容还没生效，失效也白费；到点的那次事件才有用
        if (e.effectiveAt().isAfter(e.occurredAt())) {
            return;
        }
        String outcome = "ok";
        try {
            client.post()
                    .uri(url)
                    .header(SECRET_HEADER, secret)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("tags", tagsFor(e.slug())))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException ex) {
            outcome = "failed";
            log.warn(
                    "buyer cache revalidate failed, relying on TTL: slug={}, cause={}",
                    e.slug(),
                    ex.getClass().getSimpleName());
        }
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter("shop.buyer.revalidate", "outcome", outcome).increment();
        }
    }
}
