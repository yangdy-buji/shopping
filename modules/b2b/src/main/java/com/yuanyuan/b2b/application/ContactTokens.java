package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 邮件链接令牌：签发（库里只存 HMAC）与链接。令牌放 URL 片段，不进服务端与代理的日志。 */
@Component
class ContactTokens {

    static final Duration TTL = Duration.ofMinutes(30);
    static final Duration COOLDOWN = Duration.ofSeconds(60);
    static final String LOGIN = "LOGIN";
    static final String INQUIRY_CONFIRM = "INQUIRY_CONFIRM";

    private static final Logger log = LoggerFactory.getLogger(ContactTokens.class);

    private final ContactRepository repo;
    private final B2bSecrets secrets;
    private final IdGenerator ids;
    private final Clock clock;
    private final String publicUrl;

    ContactTokens(
            ContactRepository repo,
            B2bSecrets secrets,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.b2b.public-url:}") String publicUrl,
            @Value("${shop.b2b.site-url:}") String siteUrl) {
        this.repo = repo;
        this.secrets = secrets;
        this.ids = ids;
        this.clock = clock;
        String base = publicUrl == null || publicUrl.isBlank() ? siteUrl : publicUrl;
        this.publicUrl = base == null ? "" : base.strip().replaceAll("/+$", "");
    }

    /** @param id 令牌行 id（发信幂等用） */
    record Issued(long id, String token) {

        @Override
        public String toString() {
            return "Issued[id=" + id + "]";
        }
    }

    /** 登录链接：锁联系人行判 60 秒冷却（并发的两次只签一个）；冷却中或已匿名化返回空。 */
    @Transactional
    public Optional<Issued> issueLogin(long contactId) {
        ContactRow c = repo.lock(contactId).orElse(null);
        if (c == null || c.emailCipher() == null) {
            return Optional.empty();
        }
        LocalDateTime now = now();
        LocalDateTime last = repo.lastIssued(contactId, LOGIN).orElse(null);
        if (last != null && last.plus(COOLDOWN).isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(insert(contactId, LOGIN, now));
    }

    @Transactional
    public Issued issueConfirm(long contactId) {
        return insert(contactId, INQUIRY_CONFIRM, now());
    }

    private Issued insert(long contactId, String purpose, LocalDateTime now) {
        String token = Hashes.randomToken();
        long id = ids.nextId();
        repo.insertToken(id, contactId, purpose, secrets.contactTokenHash(token), now.plus(TTL), now);
        return new Issued(id, token);
    }

    /** {@code {站点}/account#t={token}}、{@code {站点}/zh/account#t={token}}。 */
    String link(String token, String language) {
        if (publicUrl.isEmpty()) {
            log.warn("shop.b2b.public-url (B2B_PUBLIC_URL) and shop.b2b.site-url are empty: mail links will not open");
        }
        return publicUrl + ("zh".equals(language) ? "/zh" : "") + "/account#t=" + token;
    }

    /** 账户页（不带令牌，买家自己登录）：{@code {站点}/account}、{@code {站点}/zh/account}。 */
    String accountUrl(String language) {
        return publicUrl + ("zh".equals(language) ? "/zh" : "") + "/account";
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
