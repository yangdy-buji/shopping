package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.agent.domain.AssetLicense;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.infrastructure.AssetRepository;
import com.yuanyuan.agent.infrastructure.AssetRepository.AssetRow;
import com.yuanyuan.agent.infrastructure.AssetRepository.UsageRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link AssetApi} 的实现（平台 SPI 计划 G1，platform-spi #700–#719）。 */
@Service
class AssetService implements AssetApi {

    private static final Set<String> TYPES = Set.of("IMAGE", "VIDEO");
    private static final Pattern SOURCE = Pattern.compile("^(?:OWN|PARTNER|SUPPLIER:\\d{1,19}|UGC:\\d{1,19})$");
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern REF = Pattern.compile("^[A-Z_]{1,32}$");
    private static final int MAX_IDS = 200;

    private final AssetRepository repo;
    private final AssetSettings settings;
    private final IdGenerator ids;
    private final Clock clock;

    AssetService(AssetRepository repo, AssetSettings settings, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 登记

    @Override
    @Transactional
    public AssetView register(RegisterAssetCommand cmd) {
        validate(cmd);
        Set<LicenseScope> scopes = cmd.licenseScopes() != null ? cmd.licenseScopes() : defaultScopes(cmd.source());
        String sha = cmd.sha256() == null || cmd.sha256().isBlank()
                ? null
                : cmd.sha256().strip();
        if (sha != null) {
            // 同一内容已经以别的地址登记并转存过（G1b）：返回那一行
            Optional<AssetRow> same = repo.findCanonicalBySha(sha, 0L);
            if (same.isPresent()) {
                return view(same.get());
            }
        }
        String dedup = dedupHash(sha, cmd.sourceUrl(), cmd.s3Key());
        LocalDateTime now = now();
        boolean inserted = repo.insertIfAbsent(
                new AssetRow(
                        ids.nextId(),
                        cmd.type(),
                        blankToNull(cmd.sourceUrl()),
                        blankToNull(cmd.s3Key()),
                        dedup,
                        sha,
                        cmd.width(),
                        cmd.height(),
                        cmd.source(),
                        blankToNull(cmd.sourceRef()),
                        scopeJson(scopes),
                        blankToNull(cmd.licenseNote()),
                        utc(cmd.licenseExpiresAt()),
                        cmd.productId(),
                        AssetLicense.ACTIVE,
                        0,
                        0,
                        now,
                        now,
                        null,
                        null),
                cmd.operatorId(),
                now);
        AssetRow row = repo.findByDedup(dedup).orElseThrow();
        if (inserted && needsRehost(row)) {
            // 外部图片异步转存（G1b）：同一事务入队，不在登记时抓取
            repo.enqueueRehost(row.id(), now);
            row = repo.find(row.id()).orElseThrow();
        }
        return view(row);
    }

    /** 以外部地址登记、还没有自有对象的图片需要转存。 */
    static boolean needsRehost(AssetRow r) {
        return "IMAGE".equals(r.type()) && r.sourceUrl() != null && r.s3Key() == null;
    }

    /** 去重键：已知内容哈希时用它；否则外部地址的 SHA-256（{@code url:} 前缀）；再否则对象 key 的 SHA-256。 */
    static String dedupHash(String sha256, String sourceUrl, String s3Key) {
        if (sha256 != null) {
            return sha256;
        }
        if (sourceUrl != null && !sourceUrl.isBlank()) {
            return Hashes.sha256("url:" + sourceUrl.strip());
        }
        return Hashes.sha256("s3:" + s3Key.strip());
    }

    private Set<LicenseScope> defaultScopes(String source) {
        if (source.startsWith(SOURCE_SUPPLIER_PREFIX)) {
            return settings.supplierLicense(Long.parseLong(source.substring(SOURCE_SUPPLIER_PREFIX.length())));
        }
        if (SOURCE_OWN.equals(source)) {
            return EnumSet.allOf(LicenseScope.class);
        }
        return EnumSet.of(LicenseScope.SITE);
    }

    private static void validate(RegisterAssetCommand cmd) {
        boolean hasUrl = cmd.sourceUrl() != null && !cmd.sourceUrl().isBlank();
        boolean hasKey = cmd.s3Key() != null && !cmd.s3Key().isBlank();
        boolean ok = cmd.type() != null
                && TYPES.contains(cmd.type())
                && cmd.source() != null
                && SOURCE.matcher(cmd.source()).matches()
                && (hasUrl || hasKey)
                && (!hasUrl || validUrl(cmd.sourceUrl()))
                && (!hasKey || cmd.s3Key().length() <= 512)
                && (cmd.sha256() == null
                        || cmd.sha256().isBlank()
                        || SHA256.matcher(cmd.sha256().strip()).matches())
                && (cmd.width() == null || cmd.width() > 0)
                && (cmd.height() == null || cmd.height() > 0)
                && (cmd.sourceRef() == null || cmd.sourceRef().length() <= 64)
                && (cmd.licenseNote() == null || cmd.licenseNote().length() <= 512);
        if (!ok) {
            throw new BizException(AgentError.AGT_ASSET_INVALID);
        }
    }

    /** 只收 http(s) 绝对地址，最长 2048。 */
    static boolean validUrl(String url) {
        if (url.length() > 2048) {
            return false;
        }
        try {
            URI u = URI.create(url.strip());
            return ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
                    && u.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 查询

    @Override
    public AssetView get(long assetId) {
        return view(repo.find(assetId).orElseThrow(() -> new BizException(AgentError.AGT_ASSET_NOT_FOUND)));
    }

    @Override
    public PageResult<AssetView> list(AssetFilter f) {
        int page = Math.max(1, f.page());
        int size = Math.min(Math.max(f.pageSize(), 1), 100);
        String scope = f.scope() == null ? null : f.scope().name();
        List<AssetView> items =
                repo.list(f.source(), f.status(), scope, f.productId(), size, (page - 1) * size).stream()
                        .map(AssetService::view)
                        .toList();
        return new PageResult<>(items, repo.count(f.source(), f.status(), scope, f.productId()), page, size);
    }

    @Override
    public List<AssetUsageView> usagesOf(long assetId) {
        return repo.usagesOf(assetId).stream().map(AssetService::usageView).toList();
    }

    // ---------------------------------------------------------------- 引用校验

    @Override
    public UsableResult usable(List<Long> assetIds, LicenseScope usage) {
        List<Long> wanted = distinct(assetIds);
        if (usage == null) {
            throw new BizException(AgentError.AGT_ASSET_INVALID);
        }
        if (!settings.assetsEnabled()) {
            return new UsableResult(
                    wanted.isEmpty(),
                    List.of(),
                    wanted.stream()
                            .map(id -> unusable(id, AssetLicense.LIBRARY_DISABLED))
                            .toList());
        }
        Map<Long, AssetRow> rows =
                repo.findAll(wanted).stream().collect(Collectors.toMap(AssetRow::id, Function.identity()));
        Instant now = clock.instant();
        List<Long> ok = new ArrayList<>();
        List<Unusable> bad = new ArrayList<>();
        for (Long id : wanted) {
            AssetRow r = rows.get(id);
            Optional<String> reason = r == null
                    ? Optional.of(AssetLicense.NOT_FOUND)
                    : AssetLicense.unusableReason(
                            r.status(), scopes(r.licenseScopeJson()), instant(r.licenseExpiresAt()), now, usage);
            if (reason.isPresent()) {
                bad.add(unusable(id, reason.get()));
            } else {
                ok.add(id);
            }
        }
        return new UsableResult(bad.isEmpty(), List.copyOf(ok), List.copyOf(bad));
    }

    @Override
    @Transactional
    public UsableResult bindUsage(String refType, String refId, List<Long> assetIds, LicenseScope usage) {
        validRef(refType, refId);
        UsableResult r = usable(assetIds, usage);
        if (!r.allUsable()) {
            return r;
        }
        LocalDateTime now = now();
        for (Long id : r.usable()) {
            repo.insertUsage(ids.nextId(), id, refType, refId, usage.name(), now);
        }
        return r;
    }

    @Override
    @Transactional
    public void releaseUsage(String refType, String refId) {
        validRef(refType, refId);
        repo.deleteUsages(refType, refId);
    }

    private static void validRef(String refType, String refId) {
        if (refType == null
                || !REF.matcher(refType).matches()
                || refId == null
                || refId.isBlank()
                || refId.length() > 64) {
            throw new BizException(AgentError.AGT_ASSET_INVALID);
        }
    }

    // ---------------------------------------------------------------- 改授权

    @Override
    @Transactional
    public LicenseChange setLicense(SetLicenseCommand cmd) {
        if (cmd.licenseScopes() == null
                || (cmd.licenseNote() != null && cmd.licenseNote().length() > 512)) {
            throw new BizException(AgentError.AGT_ASSET_INVALID);
        }
        AssetRow cur = repo.find(cmd.assetId()).orElseThrow(() -> new BizException(AgentError.AGT_ASSET_NOT_FOUND));
        String status = cmd.revoked() ? AssetLicense.REVOKED : AssetLicense.ACTIVE;
        if (!repo.updateLicense(
                cmd.assetId(),
                scopeJson(cmd.licenseScopes()),
                blankToNull(cmd.licenseNote()),
                utc(cmd.licenseExpiresAt()),
                status,
                cmd.expectedVersion(),
                cmd.operatorId(),
                now())) {
            throw new BizException(AgentError.AGT_ASSET_VERSION_CONFLICT);
        }
        Instant now = clock.instant();
        List<AssetUsageView> affected = repo.usagesOf(cur.id()).stream()
                .filter(u -> AssetLicense.unusableReason(
                                status,
                                cmd.licenseScopes(),
                                cmd.licenseExpiresAt(),
                                now,
                                LicenseScope.valueOf(u.usageScope()))
                        .isPresent())
                .map(AssetService::usageView)
                .toList();
        return new LicenseChange(get(cur.id()), affected);
    }

    // ---------------------------------------------------------------- 工具

    private static Unusable unusable(long id, String reason) {
        return new Unusable(id, reason, AssetLicense.messageKey(reason));
    }

    private static List<Long> distinct(List<Long> ids) {
        if (ids == null) {
            return List.of();
        }
        List<Long> out = new ArrayList<>(new LinkedHashSet<>(ids));
        out.removeIf(java.util.Objects::isNull);
        if (out.size() > MAX_IDS) {
            throw new BizException(AgentError.AGT_ASSET_INVALID);
        }
        return out;
    }

    static String scopeJson(Set<LicenseScope> scopes) {
        return scopes.stream().sorted().map(s -> "\"" + s.name() + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    static Set<LicenseScope> scopes(String json) {
        return json == null ? EnumSet.noneOf(LicenseScope.class) : AssetSettings.parseScopes(json);
    }

    private static AssetView view(AssetRow r) {
        return new AssetView(
                r.id(),
                r.type(),
                r.sourceUrl(),
                r.s3Key(),
                r.sha256(),
                r.width(),
                r.height(),
                r.source(),
                r.sourceRef(),
                scopes(r.licenseScopeJson()),
                r.licenseNote(),
                instant(r.licenseExpiresAt()),
                r.productId(),
                r.status(),
                r.usageCount(),
                r.version(),
                instant(r.createdAt()),
                instant(r.updatedAt()),
                r.rehostStatus(),
                r.duplicateOf());
    }

    private static AssetUsageView usageView(UsageRow u) {
        return new AssetUsageView(
                u.assetId(), u.refType(), u.refId(), LicenseScope.valueOf(u.usageScope()), instant(u.createdAt()));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
