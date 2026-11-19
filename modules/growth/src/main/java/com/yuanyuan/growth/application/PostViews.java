package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.Unusable;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.api.PostAdminApi.PlatformLimits;
import com.yuanyuan.growth.api.PostAdminApi.PostSummary;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostAdminApi.VariantAsset;
import com.yuanyuan.growth.api.PostAdminApi.VariantView;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.domain.PlatformRules;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.CampaignRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.TaskRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 帖子视图组装：变体素材的预览地址与可用性、发布任务状态、最近一次检查。 */
@Component
class PostViews {

    private final GrowthRepository repo;
    private final AssetApi assets;
    private final ObjectProvider<ObjectStorage> storage;

    PostViews(GrowthRepository repo, AssetApi assets, ObjectProvider<ObjectStorage> storage) {
        this.repo = repo;
        this.assets = assets;
        this.storage = storage;
    }

    PostView view(PostRow p) {
        List<VariantRow> variants = repo.variantsOf(p.id());
        Map<Long, TaskRow> tasks = new HashMap<>();
        repo.tasksOf(p.id()).forEach(t -> tasks.put(t.variantId(), t));
        String campaignCode = p.campaignId() == null
                ? null
                : repo.findCampaign(p.campaignId()).map(CampaignRow::code).orElse(null);
        List<VariantView> vs = new ArrayList<>();
        for (VariantRow v : variants) {
            vs.add(variant(v, tasks.get(v.id())));
        }
        return new PostView(
                p.id(),
                PostStatus.valueOf(p.status()),
                p.source(),
                p.topic(),
                p.title(),
                p.body(),
                GrowthJson.strings(p.sellingPointsJson()),
                p.cta(),
                GrowthJson.strings(p.hashtagsJson()),
                p.campaignId(),
                campaignCode,
                p.trendTopicId(),
                p.trendEvidence(),
                GrowthJson.longs(p.productIdsJson()),
                p.aiStatus(),
                p.aiCallId(),
                p.reviewNote(),
                p.submittedBy(),
                instant(p.submittedAt()),
                p.approvedBy(),
                instant(p.approvedAt()),
                instant(p.scheduledAt()),
                GrowthJson.issues(p.checkResultJson()),
                instant(p.checkedAt()),
                vs,
                p.version(),
                p.createdBy(),
                instant(p.createdAt()),
                instant(p.updatedAt()));
    }

    PostSummary summary(PostRow p) {
        List<Platform> platforms = repo.variantsOf(p.id()).stream()
                .map(v -> Platform.valueOf(v.platform()))
                .toList();
        return new PostSummary(
                p.id(),
                PostStatus.valueOf(p.status()),
                p.source(),
                p.topic(),
                p.title(),
                platforms,
                p.campaignId(),
                instant(p.scheduledAt()),
                p.approvedBy(),
                p.version(),
                instant(p.createdAt()),
                instant(p.updatedAt()));
    }

    private VariantView variant(VariantRow v, TaskRow task) {
        Platform p = Platform.valueOf(v.platform());
        List<String> tags = GrowthJson.strings(v.hashtagsJson());
        List<Long> ids = GrowthJson.longs(v.assetIdsJson());
        List<VariantAsset> list = new ArrayList<>();
        if (!ids.isEmpty()) {
            UsableResult u = assets.usable(ids, LicenseScope.SOCIAL_ORGANIC);
            Map<Long, Unusable> bad = new HashMap<>();
            u.unusable().forEach(x -> bad.put(x.assetId(), x));
            for (Long id : ids) {
                Unusable x = bad.get(id);
                list.add(new VariantAsset(
                        id,
                        previewUrl(id),
                        x == null,
                        x == null ? null : x.reason(),
                        x == null ? null : x.messageKey()));
            }
        }
        PlatformRules.Limits l = PlatformRules.limits(p);
        List<CheckIssue> violations = GrowthJson.issues(v.violationsJson());
        return new VariantView(
                v.id(),
                p,
                v.accountId(),
                v.text(),
                tags,
                list,
                v.overlayText(),
                v.linkUrl(),
                v.shortLinkId(),
                v.shortUrl(),
                v.utmContent(),
                instant(v.scheduledAt()),
                v.publishMode(),
                v.publishStatus(),
                task == null ? null : task.status(),
                task == null ? null : instant(task.dueAt()),
                violations,
                new PlatformLimits(
                        l.maxTextLength(), l.maxHashtags(), l.minMedia(), l.maxMedia(), l.clickableLink(), l.ratios()),
                PlatformRules.composedLength(p, v.text(), tags, v.linkUrl()));
    }

    /** 后台预览地址：外部原图用原地址；自有存储的公开前缀用公开地址，私有对象用 10 分钟签名地址。不存在或取不到为空。 */
    String previewUrl(long assetId) {
        try {
            AssetView a = assets.get(assetId);
            return objectUrl(a);
        } catch (BizException e) {
            return null;
        }
    }

    String objectUrl(AssetView a) {
        if (a.sourceUrl() != null && !a.sourceUrl().isBlank()) {
            return a.sourceUrl();
        }
        if (a.s3Key() == null) {
            return null;
        }
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            return null;
        }
        try {
            if (ObjectStorage.PUBLIC_PREFIXES.stream().anyMatch(a.s3Key()::startsWith)) {
                return s.publicUrl(a.s3Key());
            }
            return s.presignGet(a.s3Key(), Duration.ofMinutes(10)).url();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    static LocalDateTime utc(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
