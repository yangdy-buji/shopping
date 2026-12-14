package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetFilter;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.analytics.api.ShortLinkAdminApi;
import com.yuanyuan.analytics.api.ShortLinkAdminApi.CreateShortLinkCommand;
import com.yuanyuan.analytics.api.ShortLinkAdminApi.ShortLinkView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi.ArchiveCommand;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.api.PostAdminApi.EditPostCommand;
import com.yuanyuan.growth.api.PostAdminApi.EditVariantCommand;
import com.yuanyuan.growth.api.PostAdminApi.PostFilter;
import com.yuanyuan.growth.api.PostAdminApi.PostSummary;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.domain.PlatformRules;
import com.yuanyuan.growth.domain.VariantLinks;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.CampaignRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 帖子草稿与编辑（平台 SPI 计划 G2 步骤 1–3、5、8）：生成（AI 在事务外）、每个变体一个短链（与变体同一事务，回滚时短链一起回滚）、
 * 编辑（素材先解除再登记社媒用途，审核通过后再编辑回到草稿并撤出发布队列）、归档、素材授权变更后置回草稿。
 */
@Service
class PostService implements PostDraftApi {

    private static final Logger log = LoggerFactory.getLogger(PostService.class);

    static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9:._-]{1,64}");
    static final int MAX_PRODUCTS = 10;
    static final int MAX_TEXT = 10_000;
    static final int MAX_ASSETS = 40;
    static final int CANDIDATE_ASSETS = 10;

    private final GrowthRepository repo;
    private final GrowthSettings settings;
    private final CreativeGenerator generator;
    private final ProductFacts facts;
    private final PostChecks checks;
    private final PostViews views;
    private final AssetApi assets;
    private final ShortLinkAdminApi shortLinks;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    PostService(
            GrowthRepository repo,
            GrowthSettings settings,
            CreativeGenerator generator,
            ProductFacts facts,
            PostChecks checks,
            PostViews views,
            AssetApi assets,
            ShortLinkAdminApi shortLinks,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.generator = generator;
        this.facts = facts;
        this.checks = checks;
        this.views = views;
        this.assets = assets;
        this.shortLinks = shortLinks;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 生成

    /**
     * 生成帖子草稿，按 requestId 幂等：已有帖子直接返回，并发写入撞唯一键时回读原帖。主题 1–255 字，趋势证据不超过 2000 字，
     * 来源只能是 MANUAL / SELECTION_REVIEW / TREND，商品去重后不超过 10 个，目标平台至少一个且指定账号须属于该平台，活动须存在。
     * 按商品事实与候选素材生成文案，在一个事务里写帖子（DRAFT）与各平台变体（建短链、绑定素材、记内容检查结果）。
     */
    @Override
    public PostView createDraft(CreatePostDraftCommand cmd) {
        settings.requireEnabled();
        if (cmd == null
                || cmd.requestId() == null
                || !REQUEST_ID.matcher(cmd.requestId()).matches()) {
            throw invalid();
        }
        var existing = repo.findPostByRequest(cmd.requestId());
        if (existing.isPresent()) {
            return views.view(existing.get());
        }
        String topic = cmd.topic() == null ? "" : cmd.topic().strip();
        if (topic.isEmpty() || topic.length() > 255) {
            throw invalid();
        }
        String evidence = cmd.trendEvidence() == null || cmd.trendEvidence().isBlank()
                ? null
                : cmd.trendEvidence().strip();
        if (evidence != null && evidence.length() > 2000) {
            throw invalid();
        }
        String source = cmd.source() == null ? SOURCE_MANUAL : cmd.source();
        if (!Set.of(SOURCE_MANUAL, SOURCE_SELECTION_REVIEW, SOURCE_TREND).contains(source)) {
            throw invalid();
        }
        List<Long> productIds =
                new ArrayList<>(new LinkedHashSet<>(cmd.productIds() == null ? List.of() : cmd.productIds()));
        if (productIds.size() > MAX_PRODUCTS) {
            throw invalid();
        }
        Map<Platform, Long> targets = targets(cmd);
        CampaignRow campaign = cmd.campaignId() == null
                ? null
                : repo.findCampaign(cmd.campaignId())
                        .orElseThrow(() -> new BizException(GrowthError.GRW_CAMPAIGN_NOT_FOUND));
        String campaignCode = campaign == null ? VariantLinks.NO_CAMPAIGN : campaign.code();

        Map<Long, ProductFacts.Fact> fs = facts.load(productIds);
        List<CreativeGenerator.AssetInput> candidates = candidateAssets(productIds);
        List<CreativeGenerator.ProductInput> productInputs = productInputs(productIds, fs);
        List<Platform> platforms = new ArrayList<>(targets.keySet());
        CreativeGenerator.Creative c = generator.generate(
                cmd.useAi(),
                topic,
                campaign == null ? null : campaign.code(),
                evidence,
                productInputs,
                candidates,
                platforms);

        String landing = landing(productIds, fs);
        LocalDateTime now = now();
        long postId = ids.nextId();
        try {
            tx.executeWithoutResult(s -> {
                insertPost(cmd, postId, campaign, topic, evidence, productIds, source, c, now);
                for (Platform p : platforms) {
                    insertVariant(
                            cmd, postId, p, c.variants().get(p), targets.get(p), landing, campaign, campaignCode, now);
                }
            });
        } catch (DuplicateKeyException e) {
            return repo.findPostByRequest(cmd.requestId()).map(views::view).orElseThrow(() -> e);
        }
        log.info("帖子草稿 {} 已生成（{} 个平台，AI {}）", postId, platforms.size(), c.aiStatus());
        return get(postId);
    }

    /** 目标平台与账号（同平台取第一个）：至少一个平台，指定的账号须存在且属于该平台。 */
    private Map<Platform, Long> targets(CreatePostDraftCommand cmd) {
        Map<Platform, Long> targets = new LinkedHashMap<>();
        if (cmd.targets() != null) {
            for (VariantTarget t : cmd.targets()) {
                if (t != null && t.platform() != null) {
                    targets.putIfAbsent(t.platform(), t.accountId());
                }
            }
        }
        if (targets.isEmpty()) {
            throw new BizException(GrowthError.GRW_PLATFORM_INVALID);
        }
        targets.forEach((p, accountId) -> {
            if (accountId != null) {
                AccountRow a = repo.findAccount(accountId)
                        .orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND));
                if (!a.platform().equals(p.name())) {
                    throw new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND);
                }
            }
        });
        return targets;
    }

    /** 生成文案用的商品输入：只含能取到商品事实的。 */
    private List<CreativeGenerator.ProductInput> productInputs(List<Long> productIds, Map<Long, ProductFacts.Fact> fs) {
        List<CreativeGenerator.ProductInput> productInputs = new ArrayList<>();
        for (Long pid : productIds) {
            ProductFacts.Fact f = fs.get(pid);
            if (f != null) {
                productInputs.add(new CreativeGenerator.ProductInput(
                        pid, f.title(), f.price() == null ? null : f.price().toPlainString()));
            }
        }
        return productInputs;
    }

    /** 写帖子主行（草稿）。在调用方事务内。 */
    private void insertPost(
            CreatePostDraftCommand cmd,
            long postId,
            CampaignRow campaign,
            String topic,
            String evidence,
            List<Long> productIds,
            String source,
            CreativeGenerator.Creative c,
            LocalDateTime now) {
        repo.insertPost(new PostRow(
                postId,
                cmd.requestId(),
                campaign == null ? null : campaign.id(),
                topic,
                cmd.trendTopicId(),
                evidence,
                GrowthJson.write(productIds),
                PostStatus.DRAFT.name(),
                source,
                c.aiStatus(),
                c.aiCallId(),
                c.title(),
                c.body(),
                GrowthJson.write(c.sellingPoints()),
                c.cta(),
                GrowthJson.write(c.hashtags()),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                cmd.operatorId(),
                0,
                now,
                now));
    }

    /** 写一个平台的变体：建短链、拼帖文链接、绑定素材用途（有不可用素材时不带图）、记内容检查结果。在调用方事务内。 */
    private void insertVariant(
            CreatePostDraftCommand cmd,
            long postId,
            Platform p,
            CreativeGenerator.VariantDraft d,
            Long accountId,
            String landing,
            CampaignRow campaign,
            String campaignCode,
            LocalDateTime now) {
        long variantId = ids.nextId();
        ShortLinkView link = shortLinks.create(new CreateShortLinkCommand(
                landing,
                p.utmSource(),
                VariantLinks.MEDIUM,
                campaignCode,
                VariantLinks.utmContent(variantId),
                variantId,
                campaign == null ? null : campaign.id(),
                cmd.operatorId()));
        String postLink =
                VariantLinks.postLink(p, VariantLinks.withUtm(landing, p, campaignCode, variantId), link.shortUrl());
        List<Long> assetIds = d.assetIds();
        if (!assetIds.isEmpty()) {
            UsableResult u = assets.bindUsage(
                    AssetApi.REF_POST_VARIANT, String.valueOf(variantId), assetIds, LicenseScope.SOCIAL_ORGANIC);
            if (!u.allUsable()) {
                assetIds = List.of();
            }
        }
        repo.insertVariant(new VariantRow(
                variantId,
                postId,
                p.name(),
                accountId,
                d.text(),
                GrowthJson.write(d.hashtags()),
                GrowthJson.write(assetIds),
                d.overlayText(),
                postLink,
                link.id(),
                link.shortUrl(),
                VariantLinks.utmContent(variantId),
                null,
                "AUTO",
                "NONE",
                GrowthJson.write(checks.contentIssues(variantId, d.text(), "text")),
                0,
                now,
                now));
    }

    /** 引用商品的社媒可用素材（每个商品最多取 10 张，总数最多 10 张）。 */
    private List<CreativeGenerator.AssetInput> candidateAssets(List<Long> productIds) {
        List<CreativeGenerator.AssetInput> out = new ArrayList<>();
        for (Long pid : productIds) {
            if (out.size() >= CANDIDATE_ASSETS) {
                break;
            }
            List<AssetView> list = assets.list(
                            new AssetFilter(null, "ACTIVE", LicenseScope.SOCIAL_ORGANIC, pid, 1, CANDIDATE_ASSETS))
                    .items();
            if (list.isEmpty()) {
                continue;
            }
            UsableResult u = assets.usable(list.stream().map(AssetView::assetId).toList(), LicenseScope.SOCIAL_ORGANIC);
            for (Long id : u.usable()) {
                if (out.size() < CANDIDATE_ASSETS) {
                    out.add(new CreativeGenerator.AssetInput(id, pid));
                }
            }
        }
        return out;
    }

    /** 落地页：第一个有商品页的引用商品，否则买家站首页。 */
    private String landing(List<Long> productIds, Map<Long, ProductFacts.Fact> fs) {
        for (Long pid : productIds) {
            ProductFacts.Fact f = fs.get(pid);
            if (f != null && f.url() != null && f.url().startsWith("/")) {
                return settings.buyerBaseUrl() + f.url();
            }
        }
        return settings.buyerBaseUrl() + "/";
    }

    // ---------------------------------------------------------------- 读

    PostView get(long postId) {
        return views.view(repo.findPost(postId).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND)));
    }

    PageResult<PostSummary> list(PostFilter f) {
        int page = Math.max(1, f.page());
        int size = Math.max(1, Math.min(100, f.pageSize()));
        String status = f.status() == null ? null : f.status().name();
        List<PostSummary> items = repo.listPosts(status, f.campaignId(), f.keyword(), (page - 1) * size, size).stream()
                .map(views::summary)
                .toList();
        return new PageResult<>(items, repo.countPosts(status, f.campaignId(), f.keyword()), page, size);
    }

    // ---------------------------------------------------------------- 编辑

    PostView editPost(EditPostCommand cmd) {
        settings.requireEnabled();
        String title = trimToNull(cmd.title(), 255);
        String body = cmd.body() == null ? null : cmd.body().strip();
        if (body != null && body.length() > MAX_TEXT) {
            throw invalid();
        }
        if (cmd.campaignId() != null && repo.findCampaign(cmd.campaignId()).isEmpty()) {
            throw new BizException(GrowthError.GRW_CAMPAIGN_NOT_FOUND);
        }
        tx.executeWithoutResult(s -> {
            PostRow p = lockForEdit(cmd.postId(), cmd.expectedVersion());
            LocalDateTime now = now();
            withdrawIfApproved(p, "EDITED_AFTER_APPROVAL", now);
            repo.updatePostContent(p.id(), p.version(), title, body, cmd.campaignId(), now);
        });
        return get(cmd.postId());
    }

    /**
     * 修改帖子的一个变体：正文不超过 10000 字、话题标签不超过 60 个、素材不超过 40 个、叠字不超过 120 字，否则 GRW_INVALID。
     * 事务内锁帖子校验版本（GRW_VERSION_CONFLICT）与可编辑状态（GRW_POST_STATE），指定账号须同平台且启用；审核通过或暂停的帖子撤出发布队列、回到草稿。
     * 先释放变体原有素材用途再按社媒自然流量重新绑定，有不可用素材抛 GRW_ASSET_UNUSABLE（details.issues 带明细）；最后写变体、记内容检查结果并更新帖子版本。
     */
    PostView editVariant(EditVariantCommand cmd) {
        settings.requireEnabled();
        String text = cmd.text() == null ? "" : cmd.text().strip();
        if (text.length() > MAX_TEXT) {
            throw invalid();
        }
        List<String> tags = PlatformRules.normalizeHashtags(cmd.hashtags());
        List<Long> assetIds = new ArrayList<>(new LinkedHashSet<>(cmd.assetIds() == null ? List.of() : cmd.assetIds()));
        if (tags.size() > 60 || assetIds.size() > MAX_ASSETS) {
            throw invalid();
        }
        String overlay = trimToNull(cmd.overlayText(), 120);
        tx.executeWithoutResult(s -> {
            PostRow p = lockForEdit(cmd.postId(), cmd.expectedVersion());
            VariantRow v = repo.variantsOf(p.id()).stream()
                    .filter(x -> x.id() == cmd.variantId())
                    .findFirst()
                    .orElseThrow(() -> new BizException(GrowthError.GRW_VARIANT_NOT_FOUND));
            if (cmd.accountId() != null) {
                AccountRow a = repo.findAccount(cmd.accountId())
                        .filter(x -> x.platform().equals(v.platform()))
                        .orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND));
                if (!"ACTIVE".equals(a.status())) {
                    throw new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND);
                }
            }
            LocalDateTime now = now();
            withdrawIfApproved(p, "EDITED_AFTER_APPROVAL", now);
            String ref = String.valueOf(v.id());
            assets.releaseUsage(AssetApi.REF_POST_VARIANT, ref);
            if (!assetIds.isEmpty()) {
                UsableResult u =
                        assets.bindUsage(AssetApi.REF_POST_VARIANT, ref, assetIds, LicenseScope.SOCIAL_ORGANIC);
                if (!u.allUsable()) {
                    List<CheckIssue> issues = u.unusable().stream()
                            .map(x -> new CheckIssue(
                                    "ASSET_UNUSABLE",
                                    v.id(),
                                    x.reason(),
                                    x.assetId(),
                                    null,
                                    -1,
                                    -1,
                                    x.messageKey(),
                                    List.of(String.valueOf(x.assetId()))))
                            .toList();
                    throw new BizException(
                            GrowthError.GRW_ASSET_UNUSABLE,
                            MessageText.of(GrowthError.GRW_ASSET_UNUSABLE),
                            Map.of("issues", issues));
                }
            }
            repo.updateVariant(
                    v.id(),
                    cmd.accountId(),
                    text,
                    GrowthJson.write(tags),
                    GrowthJson.write(assetIds),
                    overlay,
                    PostViews.utc(cmd.scheduledAt()),
                    GrowthJson.write(checks.contentIssues(v.id(), text, "text")),
                    now);
            repo.touchPost(p.id(), p.version(), now);
        });
        return get(cmd.postId());
    }

    PostView archive(ArchiveCommand cmd) {
        settings.requireEnabled();
        tx.executeWithoutResult(s -> {
            PostRow p = lock(cmd.postId());
            if (p.version() != cmd.expectedVersion()) {
                throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
            }
            PostStatus st = PostStatus.valueOf(p.status());
            if (st == PostStatus.PUBLISHED || st == PostStatus.ARCHIVED) {
                throw new BizException(GrowthError.GRW_POST_STATE);
            }
            LocalDateTime now = now();
            repo.cancelPendingTasks(p.id(), now);
            repo.resetVariantsPublish(p.id(), now);
            for (VariantRow v : repo.variantsOf(p.id())) {
                assets.releaseUsage(AssetApi.REF_POST_VARIANT, String.valueOf(v.id()));
            }
            repo.markArchived(p.id(), p.version(), now);
        });
        return get(cmd.postId());
    }

    int revertForUnlicensedAssets(List<Long> variantIds, long operatorId) {
        if (variantIds == null || variantIds.isEmpty()) {
            return 0;
        }
        Set<Long> postIds = new LinkedHashSet<>();
        repo.variantsByIds(variantIds).forEach(v -> postIds.add(v.postId()));
        int n = 0;
        for (Long postId : postIds) {
            Boolean changed = tx.execute(s -> {
                PostRow p = lock(postId);
                PostStatus st = PostStatus.valueOf(p.status());
                if (!(st.approved() || st == PostStatus.IN_REVIEW || st == PostStatus.PAUSED)) {
                    return false;
                }
                LocalDateTime now = now();
                repo.cancelPendingTasks(p.id(), now);
                repo.resetVariantsPublish(p.id(), now);
                repo.revertToDraft(p.id(), "ASSET_LICENSE_CHANGED", now);
                repo.touchPost(p.id(), p.version(), now);
                return true;
            });
            if (Boolean.TRUE.equals(changed)) {
                n++;
            }
        }
        if (n > 0) {
            log.info("素材授权变更：{} 篇帖子置回草稿（操作人 {}）", n, operatorId);
        }
        return n;
    }

    // ---------------------------------------------------------------- 工具

    private PostRow lock(long postId) {
        return repo.findPostForUpdate(postId).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
    }

    /** 锁行、核对版本与可编辑状态。 */
    private PostRow lockForEdit(long postId, int expectedVersion) {
        PostRow p = lock(postId);
        if (p.version() != expectedVersion) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        if (!PostStatus.valueOf(p.status()).editable()) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        return p;
    }

    /** 审核通过（含已排期、暂停）的帖子被修改：撤出发布队列、回到草稿，须重新审核。 */
    private void withdrawIfApproved(PostRow p, String note, LocalDateTime now) {
        PostStatus st = PostStatus.valueOf(p.status());
        if (st.approved() || st == PostStatus.PAUSED) {
            repo.cancelPendingTasks(p.id(), now);
            repo.resetVariantsPublish(p.id(), now);
            repo.revertToDraft(p.id(), note, now);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static String trimToNull(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        if (t.length() > max) {
            throw invalid();
        }
        return t;
    }

    static BizException invalid() {
        return new BizException(GrowthError.GRW_INVALID);
    }
}
