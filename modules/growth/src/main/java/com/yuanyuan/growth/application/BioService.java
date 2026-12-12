package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.analytics.api.ShortLinkAdminApi;
import com.yuanyuan.analytics.api.ShortLinkAdminApi.CreateShortLinkCommand;
import com.yuanyuan.analytics.api.ShortLinkAdminApi.ShortLinkView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.growth.api.BioAdminApi;
import com.yuanyuan.growth.api.BioApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.domain.VariantLinks;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository;
import com.yuanyuan.growth.infrastructure.LinkageRepository.BioRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * link-in-bio（平台 SPI 计划 G4 步骤 2）：公开读（{@link BioApi}）、后台管理（{@link BioAdminApi}）、Instagram / TikTok 变体发布后自动置顶
 * （{@link #pinPublished}，由发布回写与人工登记在同一事务里调用）。条目链接一律是追踪短链；读时过滤过期、隐藏与引用商品不可售的条目；图片只用已在
 * 对象存储公开前缀下的素材。
 */
@Service
class BioService implements BioApi, BioAdminApi {

    private static final Logger log = LoggerFactory.getLogger(BioService.class);

    /** 帖子正文不放链接、走主页链接的平台。 */
    static final Set<Platform> BIO_PLATFORMS = Set.of(Platform.INSTAGRAM, Platform.TIKTOK);

    static final String BIO_CAMPAIGN = "bio";
    static final int AUTO_POSITION = 0;
    static final int DEFAULT_POSITION = 100;

    private final GrowthRepository growth;
    private final LinkageRepository repo;
    private final GrowthSettings settings;
    private final ProductFacts facts;
    private final AssetApi assets;
    private final ObjectProvider<ObjectStorage> storage;
    private final ShortLinkAdminApi shortLinks;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    BioService(
            GrowthRepository growth,
            LinkageRepository repo,
            GrowthSettings settings,
            ProductFacts facts,
            AssetApi assets,
            ObjectProvider<ObjectStorage> storage,
            ShortLinkAdminApi shortLinks,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.growth = growth;
        this.repo = repo;
        this.settings = settings;
        this.facts = facts;
        this.assets = assets;
        this.storage = storage;
        this.shortLinks = shortLinks;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 公开读

    @Override
    public boolean hasPage(String handle) {
        String h = normalizeHandle(handle);
        if (h == null || !settings.bioEnabled()) {
            return false;
        }
        return growth.listAccounts().stream()
                .filter(a -> "ACTIVE".equals(a.status()))
                .filter(a -> BIO_PLATFORMS.contains(Platform.parse(a.platform())))
                .anyMatch(a -> h.equals(normalizeHandle(a.handle())));
    }

    @Override
    public BioPage entries(String handle) {
        String h = normalizeHandle(handle);
        boolean invalidHandle = handle != null && !handle.isBlank() && h == null;
        if (!settings.bioEnabled() || invalidHandle) {
            return new BioPage(h, null, List.of());
        }
        List<AccountRow> accounts = growth.listAccounts().stream()
                .filter(a -> "ACTIVE".equals(a.status()))
                .filter(a -> BIO_PLATFORMS.contains(Platform.parse(a.platform())))
                .filter(a -> h == null || h.equals(normalizeHandle(a.handle())))
                .toList();
        if (accounts.isEmpty()) {
            return new BioPage(h, null, List.of());
        }
        String displayName = h == null
                ? null
                : accounts.stream()
                        .map(AccountRow::displayName)
                        .filter(d -> d != null && !d.isBlank())
                        .findFirst()
                        .orElse(null);
        int max = settings.bioMaxEntries();
        List<BioRow> rows = repo.liveBio(accounts.stream().map(AccountRow::id).toList(), now(), max * 3);
        Map<Long, Boolean> sellable = sellable(rows);
        List<BioLink> out = new ArrayList<>();
        Set<Long> seenLinks = new LinkedHashSet<>();
        for (BioRow r : rows) {
            if (out.size() >= max) {
                break;
            }
            if (r.productId() != null && !sellable.getOrDefault(r.productId(), false)) {
                continue;
            }
            if (!seenLinks.add(r.shortLinkId())) {
                continue;
            }
            out.add(new BioLink(r.id(), r.title(), r.shortUrl(), imageUrl(r.imageAssetId()), instant(r.endsAt())));
        }
        return new BioPage(h, displayName, out);
    }

    // ---------------------------------------------------------------- 后台

    @Override
    public List<BioEntryView> list(long accountId) {
        growth.findAccount(accountId).orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND));
        List<BioRow> rows = repo.bioOfAccount(accountId);
        Map<Long, Boolean> sellable = sellable(rows);
        LocalDateTime now = now();
        return rows.stream().map(r -> view(r, sellable, now)).toList();
    }

    /**
     * 新建一条 link-in-bio 条目：账号须存在，标题 1–120 字；目标路径未给时取商品页地址，须以 / 开头、不以 // 开头且不超过 512 字，否则 GRW_INVALID。
     * 图片素材须可用于站内（GRW_ASSET_UNUSABLE），结束时间须晚于开始（开始缺省为现在），位置缺省 100、限 0–10000。
     * 事务内经短链服务建短链（campaign bio、content bio_<id base36>），写一条 MANUAL、ACTIVE 的条目。
     */
    @Override
    public BioEntryView create(CreateBioEntryCommand cmd) {
        settings.requireEnabled();
        AccountRow account = growth.findAccount(cmd.accountId())
                .orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND));
        Platform platform = Platform.parse(account.platform());
        String title = title(cmd.title());
        String path = cmd.targetPath() == null || cmd.targetPath().isBlank()
                ? null
                : cmd.targetPath().strip();
        if (path == null && cmd.productId() != null) {
            ProductFacts.Fact f = facts.load(List.of(cmd.productId())).get(cmd.productId());
            path = f == null ? null : f.url();
        }
        if (path == null || !path.startsWith("/") || path.startsWith("//") || path.length() > 512) {
            throw PostService.invalid();
        }
        if (cmd.imageAssetId() != null
                && !assets.usable(List.of(cmd.imageAssetId()), LicenseScope.SITE)
                        .allUsable()) {
            throw new BizException(GrowthError.GRW_ASSET_UNUSABLE);
        }
        LocalDateTime starts = cmd.startsAt() == null ? now() : PostViews.utc(cmd.startsAt());
        LocalDateTime ends = PostViews.utc(cmd.endsAt());
        if (ends != null && !ends.isAfter(starts)) {
            throw PostService.invalid();
        }
        int position = cmd.position() == null ? DEFAULT_POSITION : Math.max(0, Math.min(10_000, cmd.position()));
        String landing = settings.buyerBaseUrl() + path;
        long id = ids.nextId();
        tx.executeWithoutResult(s -> {
            ShortLinkView link = shortLinks.create(new CreateShortLinkCommand(
                    landing,
                    platform == null ? null : platform.utmSource(),
                    VariantLinks.MEDIUM,
                    BIO_CAMPAIGN,
                    "bio_" + Long.toString(id, 36),
                    null,
                    null,
                    cmd.operatorId()));
            LocalDateTime now = now();
            repo.insertBio(new BioRow(
                    id,
                    account.id(),
                    position,
                    title,
                    cmd.imageAssetId(),
                    link.id(),
                    link.shortUrl(),
                    cmd.productId(),
                    null,
                    "MANUAL",
                    starts,
                    ends,
                    "ACTIVE",
                    cmd.operatorId(),
                    0,
                    now,
                    now));
        });
        return get(id);
    }

    @Override
    public BioEntryView update(UpdateBioEntryCommand cmd) {
        settings.requireEnabled();
        BioRow r = repo.findBio(cmd.entryId()).orElseThrow(() -> new BizException(GrowthError.GRW_BIO_ENTRY_NOT_FOUND));
        String status = cmd.status() == null ? r.status() : cmd.status().strip().toUpperCase(Locale.ROOT);
        if (!Set.of("ACTIVE", "HIDDEN").contains(status)) {
            throw PostService.invalid();
        }
        String title = cmd.title() == null ? r.title() : title(cmd.title());
        int position = cmd.position() == null ? r.position() : Math.max(0, Math.min(10_000, cmd.position()));
        LocalDateTime starts = cmd.startsAt() == null ? r.startsAt() : PostViews.utc(cmd.startsAt());
        LocalDateTime ends = PostViews.utc(cmd.endsAt());
        if (ends != null && !ends.isAfter(starts)) {
            throw PostService.invalid();
        }
        if (repo.updateBio(r.id(), cmd.expectedVersion(), title, position, starts, ends, status, now()) == 0) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        return get(r.id());
    }

    private BioEntryView get(long id) {
        BioRow r = repo.findBio(id).orElseThrow(() -> new BizException(GrowthError.GRW_BIO_ENTRY_NOT_FOUND));
        return view(r, sellable(List.of(r)), now());
    }

    // ---------------------------------------------------------------- 发布后自动置顶

    /**
     * Instagram / TikTok 变体发出后置顶一条（指向该变体的短链，{@code growth.bio.pin-days} 天后过期）；同一变体只写一次。开关关闭时不写。
     * 在发布回写的事务里调用，失败只记日志、不影响发布结果。
     */
    void pinPublished(long variantId, LocalDateTime publishedAt) {
        if (!settings.bioEnabled()) {
            return;
        }
        try {
            VariantRow v = growth.variantsByIds(List.of(variantId)).stream()
                    .findFirst()
                    .orElse(null);
            if (v == null
                    || v.accountId() == null
                    || v.shortLinkId() == null
                    || v.shortUrl() == null
                    || !BIO_PLATFORMS.contains(Platform.parse(v.platform()))) {
                return;
            }
            PostRow p = growth.findPost(v.postId()).orElse(null);
            if (p == null) {
                return;
            }
            String title = p.title() != null && !p.title().isBlank() ? p.title() : p.topic();
            if (title.length() > 120) {
                title = title.substring(0, 120);
            }
            List<Long> assetIds = GrowthJson.longs(v.assetIdsJson());
            List<Long> productIds = GrowthJson.longs(p.productIdsJson());
            LocalDateTime at = publishedAt == null ? now() : publishedAt;
            int days = settings.bioPinDays();
            LocalDateTime now = now();
            int n = repo.insertBio(new BioRow(
                    ids.nextId(),
                    v.accountId(),
                    AUTO_POSITION,
                    title,
                    assetIds.isEmpty() ? null : assetIds.getFirst(),
                    v.shortLinkId(),
                    v.shortUrl(),
                    productIds.isEmpty() ? null : productIds.getFirst(),
                    v.id(),
                    "AUTO",
                    at,
                    days == 0 ? null : at.plusDays(days),
                    "ACTIVE",
                    0L,
                    0,
                    now,
                    now));
            if (n > 0) {
                log.info("变体 {} 发布后在主页链接页置顶 {} 天", variantId, days);
            }
        } catch (RuntimeException e) {
            log.warn("变体 {} 的主页链接置顶失败（不影响发布）：{}", variantId, e.toString());
        }
    }

    // ---------------------------------------------------------------- 工具

    private BioEntryView view(BioRow r, Map<Long, Boolean> sellable, LocalDateTime now) {
        boolean live = "ACTIVE".equals(r.status())
                && !r.startsAt().isAfter(now)
                && (r.endsAt() == null || r.endsAt().isAfter(now))
                && (r.productId() == null || sellable.getOrDefault(r.productId(), false));
        return new BioEntryView(
                r.id(),
                r.accountId(),
                r.position(),
                r.title(),
                r.imageAssetId(),
                r.shortLinkId(),
                r.shortUrl(),
                r.productId(),
                r.variantId(),
                r.source(),
                instant(r.startsAt()),
                instant(r.endsAt()),
                r.status(),
                live,
                r.version(),
                instant(r.createdAt()));
    }

    /** 条目引用商品的可售（在售且可售库存 &gt; 0），批量查一次。 */
    private Map<Long, Boolean> sellable(List<BioRow> rows) {
        List<Long> pids = rows.stream()
                .map(BioRow::productId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Boolean> out = new HashMap<>();
        if (pids.isEmpty()) {
            return out;
        }
        try {
            facts.load(pids)
                    .forEach((pid, f) -> out.put(pid, f.onSale() && f.sellable().compareTo(BigDecimal.ZERO) > 0));
        } catch (RuntimeException e) {
            // 商品与库存查询失败时宁严勿松：引用商品的条目都不展示
            log.warn("主页链接页查询商品可售失败：{}", e.toString());
        }
        return out;
    }

    private String imageUrl(Long assetId) {
        if (assetId == null) {
            return null;
        }
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            return null;
        }
        try {
            AssetView a = assets.get(assetId);
            if (!"ACTIVE".equals(a.status())
                    || a.s3Key() == null
                    || ObjectStorage.PUBLIC_PREFIXES.stream().noneMatch(a.s3Key()::startsWith)) {
                return null;
            }
            return s.publicUrl(a.s3Key());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String title(String raw) {
        String t = raw == null ? "" : raw.strip();
        if (t.isEmpty() || t.length() > 120) {
            throw PostService.invalid();
        }
        return t;
    }

    /** 账号名：去 @、去空白、小写；空为 null。 */
    static String normalizeHandle(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.strip();
        while (t.startsWith("@")) {
            t = t.substring(1);
        }
        t = t.toLowerCase(Locale.ROOT);
        return t.isEmpty() || t.length() > 64 || !t.matches("[a-z0-9._-]+") ? null : t;
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
