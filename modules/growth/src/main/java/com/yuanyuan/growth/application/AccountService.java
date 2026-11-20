package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.growth.api.GrowthAccountApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 社媒账号（平台 SPI 计划 G2 步骤 7、10；授权与令牌 G3）。 */
@Service
class AccountService implements GrowthAccountApi {

    static final Pattern HANDLE = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");

    private final GrowthRepository repo;
    private final GrowthSettings settings;
    private final IdGenerator ids;
    private final Clock clock;

    AccountService(GrowthRepository repo, GrowthSettings settings, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public List<AccountView> list() {
        return repo.listAccounts().stream().map(this::view).toList();
    }

    @Override
    public AccountView get(long accountId) {
        return view(repo.findAccount(accountId).orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND)));
    }

    @Override
    public AccountView create(SaveAccountCommand cmd) {
        settings.requireEnabled();
        if (cmd.platform() == null) {
            throw new BizException(GrowthError.GRW_PLATFORM_INVALID);
        }
        String handle = handle(cmd.handle());
        if (repo.accountExists(cmd.platform().name(), handle, 0)) {
            throw new BizException(GrowthError.GRW_ACCOUNT_DUPLICATE);
        }
        LocalDateTime now = now();
        LocalDateTime warmup = cmd.warmupUntil() != null
                ? PostViews.utc(cmd.warmupUntil())
                : now.plus(Duration.ofDays(settings.warmupDays()));
        long id = ids.nextId();
        try {
            repo.insertAccount(
                    id,
                    cmd.platform().name(),
                    handle,
                    displayName(cmd.displayName()),
                    dailyCap(cmd.dailyCap()),
                    status(cmd.status()),
                    warmup,
                    cmd.operatorId(),
                    now);
        } catch (DuplicateKeyException e) {
            throw new BizException(GrowthError.GRW_ACCOUNT_DUPLICATE);
        }
        return get(id);
    }

    @Override
    public AccountView update(long accountId, int expectedVersion, SaveAccountCommand cmd) {
        settings.requireEnabled();
        AccountRow a =
                repo.findAccount(accountId).orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND));
        if (cmd.platform() != null && !cmd.platform().name().equals(a.platform())) {
            throw new BizException(GrowthError.GRW_PLATFORM_INVALID);
        }
        String handle = handle(cmd.handle());
        if (repo.accountExists(a.platform(), handle, accountId)) {
            throw new BizException(GrowthError.GRW_ACCOUNT_DUPLICATE);
        }
        int n = repo.updateAccount(
                accountId,
                expectedVersion,
                handle,
                displayName(cmd.displayName()),
                dailyCap(cmd.dailyCap()),
                status(cmd.status()),
                cmd.warmupUntil() == null ? a.warmupUntil() : PostViews.utc(cmd.warmupUntil()),
                now());
        if (n == 0) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        return get(accountId);
    }

    private AccountView view(AccountRow a) {
        LocalDateTime now = now();
        return new AccountView(
                a.id(),
                com.yuanyuan.growth.api.Platform.valueOf(a.platform()),
                a.handle(),
                a.displayName(),
                a.providerCode(),
                a.dailyCap(),
                a.status(),
                PostViews.instant(a.warmupUntil()),
                a.warmupUntil() != null && a.warmupUntil().isAfter(now),
                PostViews.instant(a.tokenExpiresAt()),
                a.version(),
                PostViews.instant(a.createdAt()),
                PostViews.instant(a.updatedAt()));
    }

    private static String handle(String raw) {
        String h = raw == null ? "" : raw.strip().replaceFirst("^@", "");
        if (!HANDLE.matcher(h).matches()) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return h;
    }

    private static String displayName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        if (s.length() > 128) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return s;
    }

    private static int dailyCap(Integer raw) {
        int v = raw == null ? 3 : raw;
        if (v < 1 || v > 50) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return v;
    }

    private static String status(String raw) {
        String s = raw == null ? "ACTIVE" : raw.strip().toUpperCase();
        if (!STATUSES.contains(s)) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return s;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
