package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ListingError;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingSkillPackApi.SkillFile;
import com.yuanyuan.product.api.ListingSkillReleaseAdminApi;
import com.yuanyuan.product.application.listing.ListingSkillPackService.Pack;
import com.yuanyuan.product.domain.listing.SkillReleaseRules;
import com.yuanyuan.product.infrastructure.listing.ListingSkillReleaseMapper;
import com.yuanyuan.product.infrastructure.listing.ListingSkillReleaseRow;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 技能包发布：暂存生成不可变快照（对象存储私有前缀 listing-skill/，文件名含 sha256，不覆盖旧对象），双人复核后发布，废弃旧版。
 * 状态变更一律条件更新（当前状态 + row_version）。生成包与写对象存储都在数据库事务之外。
 */
@Service
class ListingSkillReleaseService implements ListingSkillReleaseAdminApi {

    private final ListingSkillReleaseMapper releases;
    private final ListingSkillPackService packs;
    private final SkillReleaseCatalog catalog;
    private final ObjectStorage storage;
    private final IdGenerator ids;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final String configuredBaseUrl;

    ListingSkillReleaseService(
            ListingSkillReleaseMapper releases,
            ListingSkillPackService packs,
            SkillReleaseCatalog catalog,
            ObjectStorage storage,
            IdGenerator ids,
            JdbcClient jdbc,
            Clock clock,
            @Value("${shop.open.public-base-url:}") String configuredBaseUrl) {
        this.releases = releases;
        this.packs = packs;
        this.catalog = catalog;
        this.storage = storage;
        this.ids = ids;
        this.jdbc = jdbc;
        this.clock = clock;
        this.configuredBaseUrl = configuredBaseUrl == null ? "" : configuredBaseUrl;
    }

    @Override
    public ReleaseView stage(long staffId, String publicBaseUrl) {
        String baseUrl = baseUrl(publicBaseUrl);
        String version = ListingSkillPackService.VERSION;
        ListingSkillReleaseRow existing = find(version);
        if (existing != null
                && (SkillReleaseRules.PUBLISHED.equals(existing.status)
                        || SkillReleaseRules.DEPRECATED.equals(existing.status))) {
            throw new BizException(ListingError.LISTING_SKILL_VERSION_PUBLISHED);
        }
        Pack pack = packs.build(baseUrl);
        List<String> failures = packs.verifyExamples(pack);
        if (!failures.isEmpty()) {
            throw new BizException(
                    ListingError.LISTING_SKILL_PACK_INVALID,
                    MessageText.variant(
                            ListingError.LISTING_SKILL_PACK_INVALID, "exampleInvalid", String.join(", ", failures)));
        }
        String changelog = SkillReleaseRules.changelogSection(
                new String(pack.files().get("CHANGELOG.md"), StandardCharsets.UTF_8), version);
        if (changelog.isEmpty()) {
            throw new BizException(
                    ListingError.LISTING_SKILL_PACK_INVALID,
                    MessageText.variant(ListingError.LISTING_SKILL_PACK_INVALID, "changelogMissing", version));
        }
        if (existing != null
                && SkillReleaseRules.STAGED.equals(existing.status)
                && pack.zipSha().equals(existing.archiveSha256)
                && baseUrl.equals(existing.baseUrl)) {
            return view(existing);
        }
        String key = SkillReleaseCatalog.ZIP_PREFIX + version + "/" + pack.zipSha() + ".zip";
        storage.put(key, "application/zip", pack.zip());
        LocalDateTime now = now();
        return existing == null
                ? insert(version, key, pack, baseUrl, changelog, staffId, now)
                : restage(existing, key, pack, baseUrl, changelog, staffId, now);
    }

    private ReleaseView insert(
            String version, String key, Pack pack, String baseUrl, String changelog, long staffId, LocalDateTime now) {
        ListingSkillReleaseRow r = new ListingSkillReleaseRow();
        r.id = ids.nextId();
        r.version = version;
        r.major = SkillReleaseRules.major(version);
        r.specVersion = ListingProtocolApi.SPEC_VERSION;
        r.archiveKey = key;
        r.archiveSha256 = pack.zipSha();
        r.baseUrl = baseUrl;
        r.changelog = changelog;
        r.status = SkillReleaseRules.STAGED;
        r.publishedBy = staffId;
        r.downloadCount = 0L;
        r.rowVersion = 0;
        r.createdAt = now;
        r.updatedAt = now;
        try {
            releases.insert(r);
        } catch (DuplicateKeyException e) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_STATE);
        }
        return view(r);
    }

    private ReleaseView restage(
            ListingSkillReleaseRow old,
            String key,
            Pack pack,
            String baseUrl,
            String changelog,
            long staffId,
            LocalDateTime now) {
        int n = releases.update(
                null,
                new UpdateWrapper<ListingSkillReleaseRow>()
                        .set("archive_key", key)
                        .set("archive_sha256", pack.zipSha())
                        .set("base_url", baseUrl)
                        .set("changelog", changelog)
                        .set("status", SkillReleaseRules.STAGED)
                        .set("published_by", staffId)
                        .set("rejected_by", null)
                        .set("reject_note", null)
                        .set("row_version", old.rowVersion + 1)
                        .set("updated_at", now)
                        .eq("id", old.id)
                        .eq("status", old.status)
                        .eq("row_version", old.rowVersion));
        if (n == 0) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_STATE);
        }
        return view(require(old.version));
    }

    @Override
    public ReleaseView approve(String version, long reviewerId, String expectedSha256) {
        ListingSkillReleaseRow r = require(version);
        requireStatus(r, SkillReleaseRules.STAGED);
        SkillReleaseRules.requireReviewer(r.publishedBy, reviewerId);
        if (!r.archiveSha256.equals(expectedSha256)) {
            throw new BizException(ListingError.LISTING_SKILL_SHA_MISMATCH);
        }
        // 对象缺失或被改动时不发布：发布后别名立刻指向它，不能指向下发不了的快照
        catalog.snapshot(r);
        LocalDateTime now = now();
        int n = releases.update(
                null,
                new UpdateWrapper<ListingSkillReleaseRow>()
                        .set("status", SkillReleaseRules.PUBLISHED)
                        .set("approved_by", reviewerId)
                        .set("published_at", now)
                        .set("row_version", r.rowVersion + 1)
                        .set("updated_at", now)
                        .eq("id", r.id)
                        .eq("status", SkillReleaseRules.STAGED)
                        .eq("row_version", r.rowVersion));
        if (n == 0) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_STATE);
        }
        catalog.evict();
        return view(require(version));
    }

    @Override
    public ReleaseView reject(String version, long reviewerId, String note) {
        if (note == null || note.isBlank() || note.length() > 512) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.skillRejectNote"));
        }
        ListingSkillReleaseRow r = require(version);
        requireStatus(r, SkillReleaseRules.STAGED);
        SkillReleaseRules.requireReviewer(r.publishedBy, reviewerId);
        int n = releases.update(
                null,
                new UpdateWrapper<ListingSkillReleaseRow>()
                        .set("status", SkillReleaseRules.REJECTED)
                        .set("rejected_by", reviewerId)
                        .set("reject_note", note.trim())
                        .set("row_version", r.rowVersion + 1)
                        .set("updated_at", now())
                        .eq("id", r.id)
                        .eq("status", SkillReleaseRules.STAGED)
                        .eq("row_version", r.rowVersion));
        if (n == 0) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_STATE);
        }
        return view(require(version));
    }

    @Override
    @Transactional
    public ReleaseView deprecate(String version, long staffId) {
        // 锁住全部已发布行：并发废弃两个版本时不会一个不剩
        List<ListingSkillReleaseRow> published = releases.selectList(new QueryWrapper<ListingSkillReleaseRow>()
                .eq("status", SkillReleaseRules.PUBLISHED)
                .last("FOR UPDATE"));
        ListingSkillReleaseRow r = require(version);
        requireStatus(r, SkillReleaseRules.PUBLISHED);
        if (published.size() <= 1) {
            throw new BizException(ListingError.LISTING_SKILL_LAST_PUBLISHED);
        }
        LocalDateTime now = now();
        int n = releases.update(
                null,
                new UpdateWrapper<ListingSkillReleaseRow>()
                        .set("status", SkillReleaseRules.DEPRECATED)
                        .set("deprecated_by", staffId)
                        .set("deprecated_at", now)
                        .set("row_version", r.rowVersion + 1)
                        .set("updated_at", now)
                        .eq("id", r.id)
                        .eq("status", SkillReleaseRules.PUBLISHED)
                        .eq("row_version", r.rowVersion));
        if (n == 0) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_STATE);
        }
        catalog.evict();
        return view(require(version));
    }

    @Override
    public List<ReleaseView> list() {
        return releases.selectList(new QueryWrapper<ListingSkillReleaseRow>()).stream()
                .sorted(Comparator.comparing((ListingSkillReleaseRow r) -> r.version, SkillReleaseRules::compare)
                        .reversed())
                .map(ListingSkillReleaseService::view)
                .toList();
    }

    @Override
    public List<ReleaseFile> files(String version) {
        ListingSkillReleaseRow r = require(version);
        return catalog.snapshot(r).files().entrySet().stream()
                .map(e ->
                        new ReleaseFile(e.getKey(), e.getValue().length, ListingSkillPackService.sha256(e.getValue())))
                .toList();
    }

    @Override
    public SkillFile archive(String version) {
        ListingSkillReleaseRow r = require(version);
        return new SkillFile(
                ListingSkillPackService.ZIP,
                "application/zip",
                catalog.snapshot(r).zip(),
                r.archiveSha256);
    }

    @Override
    public ReleaseOverview overview(Instant since) {
        List<ClientPassRate> rates = jdbc.sql("""
                        SELECT client_type,
                               COUNT(*) AS total,
                               SUM(CASE WHEN status <> 'VALIDATION_FAILED' THEN 1 ELSE 0 END) AS passed
                          FROM listing_submission
                         WHERE revision = 1 AND created_at >= :since
                         GROUP BY client_type
                         ORDER BY client_type
                        """)
                .param("since", LocalDateTime.ofInstant(since, ZoneOffset.UTC))
                .query((rs, i) ->
                        new ClientPassRate(rs.getString("client_type"), rs.getLong("total"), rs.getLong("passed")))
                .list();
        return new ReleaseOverview(
                ListingSkillPackService.VERSION, packs.currentVersion(), normalize(configuredBaseUrl), rates);
    }

    /** 配置优先（生产由部署脚本推导）；只有未配置（dev 经端口访问）才用操作人填写的地址。 */
    private String baseUrl(String requested) {
        String url = normalize(configuredBaseUrl);
        if (url.isEmpty()) {
            url = normalize(requested);
        }
        if (!url.matches("https?://[^\\s/]+(/[^\\s]*)?") || url.length() > 255) {
            throw new BizException(ListingError.LISTING_SKILL_BASE_URL_REQUIRED);
        }
        return url;
    }

    private static String normalize(String url) {
        String u = url == null ? "" : url.trim();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private ListingSkillReleaseRow find(String version) {
        return releases.selectOne(new QueryWrapper<ListingSkillReleaseRow>().eq("version", version));
    }

    private ListingSkillReleaseRow require(String version) {
        ListingSkillReleaseRow r = find(version);
        if (r == null) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_NOT_FOUND);
        }
        return r;
    }

    private static void requireStatus(ListingSkillReleaseRow r, String status) {
        if (!status.equals(r.status)) {
            throw new BizException(ListingError.LISTING_SKILL_RELEASE_STATE);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static ReleaseView view(ListingSkillReleaseRow r) {
        return new ReleaseView(
                r.id,
                r.version,
                r.major,
                r.specVersion,
                r.archiveSha256,
                r.baseUrl,
                r.changelog,
                r.status,
                r.publishedBy,
                r.approvedBy,
                r.rejectedBy,
                r.rejectNote,
                r.deprecatedBy,
                instant(r.publishedAt),
                instant(r.deprecatedAt),
                r.downloadCount == null ? 0 : r.downloadCount,
                instant(r.createdAt));
    }
}
