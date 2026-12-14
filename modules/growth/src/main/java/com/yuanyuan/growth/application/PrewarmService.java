package com.yuanyuan.growth.application;

import com.yuanyuan.common.net.PrivateAddresses;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.growth.infrastructure.PublishRepository;
import com.yuanyuan.growth.infrastructure.PublishRepository.Task;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 发布前预热（平台 SPI 计划 G3 步骤 6；引流页避坑「发帖时间可预知却没做准备」）：到期前 {@code growth.publish.prewarm-minutes}（15）分钟内的自动任务，
 * 对帖子链接（Pinterest 的商品页、其余平台的短链，跟随跳转到商品页）发一次 HEAD，只为让 CDN / ISR 缓存热起来；失败不影响发布，也不重试。
 *
 * <p>链接来自运营配置，仍按外部地址对待（全局 review 2026-12-13 M6，变更 iteration-5 #1004）：HttpClient 不自动跟随跳转，由这里逐跳处理
 * （最多 {@link #MAX_REDIRECTS} 跳），每一跳先解析主机，落在内网或保留段（common-core {@link PrivateAddresses}）就停下；
 * dev 等落地页本就在内网的环境用 {@code shop.growth.prewarm.allow-private-hosts=true} 放开。
 */
@Service
class PrewarmService {

    private static final Logger log = LoggerFactory.getLogger(PrewarmService.class);
    static final Duration TIMEOUT = Duration.ofSeconds(5);
    static final int MAX_REDIRECTS = 3;

    private final PublishRepository repo;
    private final GrowthRepository growth;
    private final GrowthSettings settings;
    private final Clock clock;
    /** 主机是否禁止访问（缺省：解析到内网或保留段）。 */
    private final Predicate<String> blockedHost;

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Autowired
    PrewarmService(
            PublishRepository repo,
            GrowthRepository growth,
            GrowthSettings settings,
            Clock clock,
            @Value("${shop.growth.prewarm.allow-private-hosts:false}") boolean allowPrivateHosts) {
        this(repo, growth, settings, clock, allowPrivateHosts ? host -> false : PrivateAddresses::resolvesToPrivate);
    }

    PrewarmService(
            PublishRepository repo,
            GrowthRepository growth,
            GrowthSettings settings,
            Clock clock,
            Predicate<String> blockedHost) {
        this.repo = repo;
        this.growth = growth;
        this.settings = settings;
        this.clock = clock;
        this.blockedHost = blockedHost;
    }

    int run(int limit) {
        int minutes = settings.prewarmMinutes();
        if (minutes <= 0) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<Task> tasks = repo.toPrewarm(now, now.plusMinutes(minutes), limit);
        int n = 0;
        for (Task t : tasks) {
            repo.markPrewarmed(t.id(), now);
            VariantRow v = growth.variantsByIds(List.of(t.variantId())).stream()
                    .findFirst()
                    .orElse(null);
            String url =
                    v == null ? null : (v.linkUrl() != null && !v.linkUrl().isBlank() ? v.linkUrl() : v.shortUrl());
            if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
                continue;
            }
            try {
                if (warm(url)) {
                    n++;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return n;
            } catch (Exception e) {
                log.info("预热发布任务 {} 的落地页失败（{}），不影响发布", t.id(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    /**
     * 对链接发 HEAD，逐跳跟随 3xx（最多 {@link #MAX_REDIRECTS} 跳）。
     *
     * @return 拿到非跳转应答为 true；主机被拦、跳转缺 Location / 非 http(s) / 超过跳数为 false
     */
    boolean warm(String url) throws Exception {
        URI uri = URI.create(url);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))) {
                return false;
            }
            if (blockedHost.test(uri.getHost())) {
                log.info("预热跳过内网或保留地址的主机");
                return false;
            }
            HttpResponse<Void> res = http.send(
                    HttpRequest.newBuilder(uri)
                            .timeout(TIMEOUT)
                            .method("HEAD", HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            int code = res.statusCode();
            if (code < 300 || code >= 400) {
                return true;
            }
            String location = res.headers().firstValue("Location").orElse(null);
            if (location == null || location.isBlank()) {
                return false;
            }
            uri = uri.resolve(location);
        }
        return false;
    }
}
