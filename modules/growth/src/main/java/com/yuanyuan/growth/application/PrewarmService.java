package com.yuanyuan.growth.application;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 发布前预热（平台 SPI 计划 G3 步骤 6；引流页避坑「发帖时间可预知却没做准备」）：到期前 {@code growth.publish.prewarm-minutes}（15）分钟内的自动任务，
 * 对帖子链接（Pinterest 的商品页、其余平台的短链，跟随跳转到商品页）发一次 HEAD，只为让 CDN / ISR 缓存热起来；失败不影响发布，也不重试。
 */
@Service
class PrewarmService {

    private static final Logger log = LoggerFactory.getLogger(PrewarmService.class);
    static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final PublishRepository repo;
    private final GrowthRepository growth;
    private final GrowthSettings settings;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    PrewarmService(PublishRepository repo, GrowthRepository growth, GrowthSettings settings, Clock clock) {
        this.repo = repo;
        this.growth = growth;
        this.settings = settings;
        this.clock = clock;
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
                http.send(
                        HttpRequest.newBuilder(URI.create(url))
                                .timeout(TIMEOUT)
                                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.discarding());
                n++;
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return n;
                }
                log.info("预热发布任务 {} 的落地页失败（{}），不影响发布", t.id(), e.getClass().getSimpleName());
            }
        }
        return n;
    }
}
