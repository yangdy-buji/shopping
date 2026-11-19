package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.AnalyticsError;
import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.infrastructure.ProductTrafficRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** {@link ProductTrafficApi} 实现（平台 SPI 计划 X1）。 */
@Service
class ProductTrafficService implements ProductTrafficApi {

    static final Duration MAX_RANGE = Duration.ofDays(92);
    /** 商品详情页路径 {@code /p/<slug>-<款 id>}。 */
    static final Pattern PRODUCT_PATH = Pattern.compile("/p/([a-z0-9-]+?)-(\\d+)/?$");

    private final ProductTrafficRepository repo;

    ProductTrafficService(ProductTrafficRepository repo) {
        this.repo = repo;
    }

    @Override
    public List<ProductOrders> ordersByProduct(Instant from, Instant to, int limit) {
        check(from, to);
        return repo.ordersByProduct(utc(from), utc(to), clamp(limit)).stream()
                .map(r -> new ProductOrders(
                        r.productId(),
                        r.title() == null ? "" : r.title(),
                        r.orders(),
                        r.attributedOrders(),
                        Money.of(r.revenue(), java.util.Currency.getInstance(r.currency()))))
                .toList();
    }

    @Override
    public List<FamilyClicks> shortLinkClicksByFamily(Instant from, Instant to, int limit) {
        check(from, to);
        Map<Long, FamilyClicks> byFamily = new LinkedHashMap<>();
        for (ProductTrafficRepository.TargetClicks t : repo.productLinkClicks(utc(from), utc(to), MAX_LIMIT)) {
            family(t.targetUrl())
                    .ifPresent(f -> byFamily.merge(
                            f.familyId(),
                            new FamilyClicks(f.familyId(), f.slug(), t.clicks()),
                            (a, b) -> new FamilyClicks(a.familyId(), a.slug(), a.clicks() + b.clicks())));
        }
        List<FamilyClicks> out = new ArrayList<>(byFamily.values());
        out.sort((a, b) -> Long.compare(b.clicks(), a.clicks()));
        return out.subList(0, Math.min(out.size(), clamp(limit)));
    }

    /** 从短链目标地址取款 id 与 slug；不是商品详情页为空。 */
    static Optional<FamilyClicks> family(String targetUrl) {
        try {
            String path = URI.create(targetUrl).getPath();
            Matcher m = path == null ? null : PRODUCT_PATH.matcher(path);
            if (m == null || !m.find()) {
                return Optional.empty();
            }
            return Optional.of(new FamilyClicks(Long.parseLong(m.group(2)), m.group(1), 0));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static void check(Instant from, Instant to) {
        if (from == null
                || to == null
                || !from.isBefore(to)
                || Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
            throw new BizException(AnalyticsError.ANA_REPORT_RANGE_INVALID);
        }
    }

    private static int clamp(int limit) {
        return Math.max(1, Math.min(MAX_LIMIT, limit));
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
