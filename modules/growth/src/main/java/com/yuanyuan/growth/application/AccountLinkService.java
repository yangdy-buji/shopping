package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.growth.api.AccountLinkApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import com.yuanyuan.growth.infrastructure.PublishRepository;
import com.yuanyuan.growth.infrastructure.PublishRepository.Link;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AccountLinkPort.LinkedAccount;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PublishCapability;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 社媒账号授权（平台 SPI 计划 G3；总控派工：OAuth 走聚合服务的连接链接，令牌不落库）。见 {@link AccountLinkApi}。
 *
 * <p>回调 state = {@code SignedTokens}（HMAC，用途 growth-link，主体 账号 id:提供方:操作人，30 分钟）。同步只认提供方列出的账号：同平台、账号名相同
 * （忽略大小写与开头的 @），或提供方在该平台只有一个账号。
 */
@Service
class AccountLinkService implements AccountLinkApi {

    private static final Logger log = LoggerFactory.getLogger(AccountLinkService.class);
    static final String STATE_PURPOSE = "growth-link";
    static final Duration STATE_TTL = Duration.ofMinutes(30);

    private final GrowthRepository growth;
    private final PublishRepository repo;
    private final PublishProviders providers;
    private final GrowthSettings settings;
    private final SecurityKeys keys;
    private final Clock clock;
    private final String adminBaseUrl;

    AccountLinkService(
            GrowthRepository growth,
            PublishRepository repo,
            PublishProviders providers,
            GrowthSettings settings,
            SecurityKeys keys,
            Clock clock,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.growth = growth;
        this.repo = repo;
        this.providers = providers;
        this.settings = settings;
        this.keys = keys;
        this.clock = clock;
        String b = adminBaseUrl == null ? "" : adminBaseUrl.strip();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        this.adminBaseUrl = b;
    }

    @Override
    public List<AccountLinkView> links(long accountId) {
        AccountRow a = account(accountId);
        Platform p = Platform.valueOf(a.platform());
        Map<String, Link> existing = new HashMap<>();
        repo.linksOf(accountId).forEach(l -> existing.put(l.providerCode(), l));
        List<String> codes = providers.boundCodes();
        List<AccountLinkView> out = new ArrayList<>();
        for (int i = 0; i < codes.size(); i++) {
            String code = codes.get(i);
            boolean available = providers.profile(code).map(x -> x.covers(p)).orElse(false);
            Link l = existing.get(code);
            out.add(new AccountLinkView(
                    code,
                    providers.displayName(code),
                    i == 0,
                    available,
                    l == null ? "NONE" : l.status(),
                    l == null ? null : l.accountRef(),
                    l == null ? null : l.extHandle(),
                    l == null ? null : instant(l.linkedAt()),
                    l == null ? null : instant(l.checkedAt()),
                    l == null ? null : l.lastError()));
        }
        return out;
    }

    @Override
    public ConnectLinkView connectLink(long accountId, String providerCode, long operatorId) {
        settings.requireEnabled();
        AccountRow a = account(accountId);
        String code = bound(providerCode, a);
        Instant exp = clock.instant().plus(STATE_TTL);
        String state =
                SignedTokens.issue(keys.hmacKey(), STATE_PURPOSE, accountId + ":" + code + ":" + operatorId, exp);
        String redirect =
                adminBaseUrl + "/growth/accounts?link=" + accountId + "&provider=" + enc(code) + "&state=" + enc(state);
        Platform p = Platform.valueOf(a.platform());
        try {
            AccountLinkPort.ConnectLink link = providers.call(
                    code,
                    (pv, ctx) -> pv.accountLink()
                            .orElseThrow(() -> SpiException.unsupported("account link"))
                            .connectLink(ctx, new AccountLinkPort.ConnectRequest(p, redirect, state)));
            log.info("账号 {} 取 {} 的连接链接（操作人 {}）", accountId, code, operatorId);
            return new ConnectLinkView(link.url(), link.expiresAt());
        } catch (SpiException e) {
            log.warn("账号 {} 取 {} 的连接链接失败（{}）", accountId, code, e.kind());
            throw new BizException(GrowthError.GRW_PROVIDER_UNAVAILABLE);
        }
    }

    @Override
    public List<AccountLinkView> completeLink(
            long accountId, String providerCode, String state, String accountRef, long operatorId) {
        settings.requireEnabled();
        Optional<String> subject = state == null
                ? Optional.empty()
                : SignedTokens.verify(keys.hmacKey(), STATE_PURPOSE, state, clock.instant());
        String[] parts = subject.map(s -> s.split(":")).orElse(new String[0]);
        if (parts.length != 3
                || !parts[0].equals(String.valueOf(accountId))
                || !parts[1].equals(providerCode)
                || !parts[2].equals(String.valueOf(operatorId))) {
            throw new BizException(GrowthError.GRW_LINK_STATE_INVALID);
        }
        AccountRow a = account(accountId);
        sync(a, bound(providerCode, a), accountRef);
        return links(accountId);
    }

    @Override
    public List<AccountLinkView> syncLinks(long accountId, long operatorId) {
        settings.requireEnabled();
        AccountRow a = account(accountId);
        Platform p = Platform.valueOf(a.platform());
        for (String code : providers.boundCodes()) {
            boolean linkable = providers
                    .profile(code)
                    .map(x -> x.covers(p) && x.has(PublishCapability.ACCOUNT_LINK))
                    .orElse(false);
            if (linkable) {
                sync(a, code, null);
            }
        }
        log.info("账号 {} 同步授权状态（操作人 {}）", accountId, operatorId);
        return links(accountId);
    }

    private void sync(AccountRow a, String code, String preferredRef) {
        Platform p = Platform.valueOf(a.platform());
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<LinkedAccount> listed;
        try {
            listed = providers.call(
                    code,
                    (pv, ctx) -> pv.accountLink()
                            .orElseThrow(() -> SpiException.unsupported("account link"))
                            .linkedAccounts(ctx));
        } catch (SpiException e) {
            log.warn("账号 {} 与 {} 同步失败（{}）", a.id(), code, e.kind());
            repo.setLinkStatus(a.id(), code, statusOf(a.id(), code), code + ":" + e.kind(), now);
            return;
        }
        List<LinkedAccount> same =
                listed.stream().filter(x -> x.platform() == p).toList();
        LinkedAccount match = same.stream()
                .filter(x -> preferredRef != null && preferredRef.equals(x.accountRef()))
                .findFirst()
                .or(() -> same.stream()
                        .filter(x -> handleEquals(x.handle(), a.handle()))
                        .findFirst())
                .or(() -> same.size() == 1 ? Optional.of(same.getFirst()) : Optional.empty())
                .orElse(null);
        if (match == null) {
            if (repo.linksOf(a.id()).stream().anyMatch(l -> l.providerCode().equals(code))) {
                repo.setLinkStatus(a.id(), code, "UNLINKED", null, now);
            }
            return;
        }
        repo.upsertLink(
                a.id(),
                code,
                match.accountRef(),
                match.handle(),
                match.reauthRequired() ? "NEEDS_REAUTH" : "LINKED",
                now);
    }

    private String statusOf(long accountId, String code) {
        return repo.linksOf(accountId).stream()
                .filter(l -> l.providerCode().equals(code))
                .map(Link::status)
                .findFirst()
                .orElse("UNLINKED");
    }

    private String bound(String providerCode, AccountRow a) {
        if (providerCode == null || !providers.boundCodes().contains(providerCode)) {
            throw new BizException(GrowthError.GRW_PROVIDER_UNAVAILABLE);
        }
        Platform p = Platform.valueOf(a.platform());
        boolean ok = providers
                .profile(providerCode)
                .map(x -> x.covers(p) && x.has(PublishCapability.ACCOUNT_LINK))
                .orElse(false);
        if (!ok) {
            throw new BizException(GrowthError.GRW_PROVIDER_UNAVAILABLE);
        }
        return providerCode;
    }

    private AccountRow account(long id) {
        return growth.findAccount(id).orElseThrow(() -> new BizException(GrowthError.GRW_ACCOUNT_NOT_FOUND));
    }

    static boolean handleEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return a.strip()
                .replaceFirst("^@", "")
                .toLowerCase(Locale.ROOT)
                .equals(b.strip().replaceFirst("^@", "").toLowerCase(Locale.ROOT));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
