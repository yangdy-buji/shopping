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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 邮件链接令牌：签发（库里只存 HMAC）与链接。令牌放 URL 片段，不进服务端与代理的日志。 */
@Component
class ContactTokens {

    static final Duration TTL = Duration.ofMinutes(30);
    static final Duration COOLDOWN = Duration.ofSeconds(60);
    /** 同一联系人 24 小时内的确认信上限。 */
    static final int CONFIRMS_PER_DAY = 5;

    /** 与过期令牌的留存（{@link AttachmentService#TOKEN_RETENTION}）一致：行还在时才判得出用没用过。 */
    static final Duration INQUIRY_MAX_AGE = Duration.ofDays(7);

    static final String LOGIN = "LOGIN";
    static final String INQUIRY_CONFIRM = "INQUIRY_CONFIRM";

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

    /**
     * @param id 发信幂等用：登录链接是令牌行 id，确认链接是询盘 id
     * @param emailCipher 签发时（持联系人行锁）登记的邮箱；发信只用它，不用之前读到的
     */
    record Issued(long id, String token, byte[] emailCipher) {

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
        return Optional.of(insert(c, LOGIN, now));
    }

    /**
     * 询盘确认链接：锁联系人行；同一询盘补投时还是那一个（没用过、首次签发不到 24 小时的延长）；询盘超过 7 天不再签
     * （用过或过期的行可能已清理，重插会让旧链接又能用）。同一联系人 24 小时内最多 {@value #CONFIRMS_PER_DAY} 个，
     * 超过返回空（拿别人的邮箱反复提交不能变成轰炸）。
     */
    @Transactional
    public Optional<Issued> issueConfirm(long contactId, long inquiryId, LocalDateTime inquiryCreatedAt) {
        ContactRow c = repo.lock(contactId).orElse(null);
        if (c == null || c.emailCipher() == null) {
            return Optional.empty();
        }
        LocalDateTime now = now();
        String token = secrets.confirmToken(inquiryId);
        String hash = secrets.contactTokenHash(token);
        if (!repo.extendToken(hash, now.plus(TTL), now.minusHours(24))) {
            if (tooOld(inquiryCreatedAt)) {
                return Optional.empty();
            }
            if (repo.countIssuedSince(contactId, INQUIRY_CONFIRM, now.minusHours(24)) >= CONFIRMS_PER_DAY) {
                return Optional.empty();
            }
            repo.insertToken(ids.nextId(), contactId, INQUIRY_CONFIRM, hash, now.plus(TTL), now);
        }
        return Optional.of(new Issued(inquiryId, token, c.emailCipher()));
    }

    boolean tooOld(LocalDateTime inquiryCreatedAt) {
        return inquiryCreatedAt.isBefore(now().minus(INQUIRY_MAX_AGE));
    }

    /** 站点地址配了没有：没配的链接打不开，不签也不发。 */
    boolean linkable() {
        return !publicUrl.isEmpty();
    }

    /** 更正邮箱后的验证链接：只给还没验证、邮箱还是这一个的；不看冷却（事件补投时再签一个，发信按每次更正去重）。 */
    @Transactional
    public Optional<Issued> issueVerification(long contactId, String emailHash) {
        ContactRow c = repo.lock(contactId).orElse(null);
        if (c == null
                || c.emailCipher() == null
                || !"UNVERIFIED".equals(c.status())
                || !secrets.emailHash(secrets.decrypt(c.emailCipher())).equals(emailHash)) {
            return Optional.empty();
        }
        return Optional.of(insert(c, LOGIN, now()));
    }

    private Issued insert(ContactRow c, String purpose, LocalDateTime now) {
        String token = Hashes.randomToken();
        long id = ids.nextId();
        repo.insertToken(id, c.id(), purpose, secrets.contactTokenHash(token), now.plus(TTL), now);
        return new Issued(id, token, c.emailCipher());
    }

    /** {@code {站点}/account#t={token}}、{@code {站点}/zh/account#t={token}}。 */
    String link(String token, String language) {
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
