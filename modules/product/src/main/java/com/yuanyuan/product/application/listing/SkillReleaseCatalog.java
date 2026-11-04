package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ListingError;
import com.yuanyuan.product.domain.listing.SkillReleaseRules;
import com.yuanyuan.product.infrastructure.listing.ListingSkillReleaseMapper;
import com.yuanyuan.product.infrastructure.listing.ListingSkillReleaseRow;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 已发布的技能包快照（切片 U4，变更 iteration-5 #271）：别名指向短缓存（公开接口不每次查库，发布实例立即失效，其他实例最多延迟 30 秒）；
 * 快照按 sha256 缓存，内容不可变。下发前校验对象内容与发布记录的 sha256 一致，不一致不下发。
 */
@Component
class SkillReleaseCatalog {

    private static final Logger log = LoggerFactory.getLogger(SkillReleaseCatalog.class);

    static final String ZIP_PREFIX = "listing-skill/";
    static final Duration POINTER_TTL = Duration.ofSeconds(30);
    private static final long MAX_ARCHIVE_BYTES = 32L * 1024 * 1024;

    record Snapshot(byte[] zip, Map<String, byte[]> files) {}

    private record Pointer(List<ListingSkillReleaseRow> rows, Instant expiresAt) {}

    private final ListingSkillReleaseMapper releases;
    private final ObjectStorage storage;
    private final Clock clock;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();
    private volatile Pointer pointer;

    SkillReleaseCatalog(ListingSkillReleaseMapper releases, ObjectStorage storage, Clock clock) {
        this.releases = releases;
        this.storage = storage;
        this.clock = clock;
    }

    /** 是否已有发布记录；没有时技能包退回运行时生成（首个版本发布之前）。 */
    boolean hasReleases() {
        return !served().isEmpty();
    }

    Optional<ListingSkillReleaseRow> resolve(String alias) {
        return SkillReleaseRules.resolve(alias, served(), r -> r.version, r -> r.status);
    }

    private List<ListingSkillReleaseRow> served() {
        Pointer p = pointer;
        Instant now = clock.instant();
        if (p != null && p.expiresAt().isAfter(now)) {
            return p.rows();
        }
        List<ListingSkillReleaseRow> rows = releases.selectList(new QueryWrapper<ListingSkillReleaseRow>()
                .in("status", SkillReleaseRules.PUBLISHED, SkillReleaseRules.DEPRECATED));
        pointer = new Pointer(List.copyOf(rows), now.plus(POINTER_TTL));
        return rows;
    }

    void evict() {
        pointer = null;
    }

    /** 读快照并校验 sha256；缺失或不一致抛 LISTING_SKILL_FILE_NOT_FOUND（公开接口不暴露原因，错误日志只记版本）。 */
    Snapshot snapshot(ListingSkillReleaseRow r) {
        Snapshot cached = snapshots.get(r.archiveSha256);
        if (cached != null) {
            return cached;
        }
        byte[] zip = storage.get(r.archiveKey, MAX_ARCHIVE_BYTES).orElse(null);
        if (zip == null || !ListingSkillPackService.sha256(zip).equals(r.archiveSha256)) {
            log.error("skill package snapshot missing or altered: version={}", r.version);
            throw new BizException(ListingError.LISTING_SKILL_FILE_NOT_FOUND);
        }
        Snapshot s = new Snapshot(zip, unzip(zip));
        snapshots.put(r.archiveSha256, s);
        return s;
    }

    /** 下载量（应用直接托管时）：计数失败不影响下载。 */
    void countDownload(ListingSkillReleaseRow r) {
        try {
            releases.incrementDownloads(r.id);
        } catch (RuntimeException e) {
            log.warn("skill download count failed: version={} error={}", r.version, e.toString());
        }
    }

    static Map<String, byte[]> unzip(byte[] zip) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                String name = e.getName().startsWith(ListingSkillPackService.ZIP_ROOT)
                        ? e.getName().substring(ListingSkillPackService.ZIP_ROOT.length())
                        : e.getName();
                files.put(name, in.readAllBytes());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }
}
