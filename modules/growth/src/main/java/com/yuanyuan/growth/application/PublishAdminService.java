package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PublishAdminApi;
import com.yuanyuan.growth.infrastructure.PublishRepository;
import com.yuanyuan.growth.infrastructure.PublishRepository.Task;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 发布执行的后台操作（平台 SPI 计划 G3）。 */
@Service
class PublishAdminService implements PublishAdminApi {

    private static final Logger log = LoggerFactory.getLogger(PublishAdminService.class);

    private final PublishRepository repo;
    private final PublishProviders providers;
    private final GrowthSettings settings;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final BioService bio;

    PublishAdminService(
            PublishRepository repo,
            PublishProviders providers,
            GrowthSettings settings,
            TransactionTemplate tx,
            BioService bio,
            Clock clock) {
        this.bio = bio;
        this.repo = repo;
        this.providers = providers;
        this.settings = settings;
        this.tx = tx;
        this.clock = clock;
    }

    @Override
    public PublishStatusView status() {
        List<Platform> on = Arrays.stream(Platform.values())
                .filter(settings::platformPublishEnabled)
                .toList();
        return new PublishStatusView(settings.publishEnabled(), on, providers.boundCodes());
    }

    @Override
    public VariantPublishResult markManualPublished(long variantId, String externalUrl, long operatorId) {
        settings.requireEnabled();
        String url = externalUrl == null ? "" : externalUrl.strip();
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        if (!"https".equals(u.getScheme()) || u.getHost() == null || url.length() > 1024) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Task t = repo.findByVariant(variantId).orElseThrow(() -> new BizException(GrowthError.GRW_MANUAL_NOT_DUE));
        Boolean ok = tx.execute(s -> {
            if (repo.markManualDone(variantId, now) != 1) {
                return false;
            }
            repo.variantPublished(variantId, "MANUAL", null, url, now, now);
            repo.refreshPostStatus(t.postId(), now);
            bio.pinPublished(variantId, now);
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) {
            throw new BizException(GrowthError.GRW_MANUAL_NOT_DUE);
        }
        log.info("变体 {} 登记为人工已发布（操作人 {}）", variantId, operatorId);
        return new VariantPublishResult(variantId, "PUBLISHED", url);
    }
}
