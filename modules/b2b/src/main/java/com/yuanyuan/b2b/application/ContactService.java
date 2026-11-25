package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.domain.CompanyDedup;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 采购商本人的资料。 */
@Service("b2bContactService")
class ContactService implements ContactApi {

    private final ContactRepository repo;
    private final B2bSecrets secrets;
    private final IdGenerator ids;
    private final Clock clock;

    ContactService(ContactRepository repo, B2bSecrets secrets, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.secrets = secrets;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public boolean isActive(long contactId) {
        return repo.status(contactId).filter("ACTIVE"::equals).isPresent();
    }

    @Override
    public ContactProfile profile(long contactId) {
        return view(repo.find(contactId)
                .filter(ContactRow::active)
                .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND)));
    }

    @Override
    @Transactional
    public ContactProfile update(UpdateContactCommand cmd) {
        String name = B2bFields.line("displayName", cmd.displayName(), B2bFields.NAME, true);
        String phone = B2bFields.line("phone", cmd.phone(), B2bFields.PHONE, false);
        String company = B2bFields.line("company", cmd.company(), B2bFields.COMPANY, true);
        String market = B2bFields.line("market", cmd.market(), B2bFields.MARKET, false);
        String language = B2bFields.language(cmd.language());
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        try {
            return update(cmd.contactId(), name, phone, company, market, language, now);
        } catch (DuplicateKeyException | PessimisticLockingFailureException e) {
            // 同时有人用同一公司名建了公司，或锁没等到：前端重试即可
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    /** 加锁顺序：公司（按 id 升序）→ 联系人，与提交询盘时“加入已有公司”一致：改名与加入同一公司串行。 */
    private ContactProfile update(
            long contactId,
            String name,
            String phone,
            String company,
            String market,
            String language,
            LocalDateTime now) {
        ContactRow seen = active(repo.find(contactId));
        String email = secrets.decrypt(seen.emailCipher());
        boolean renamed = !company.equals(seen.companyName());
        String key = renamed
                ? CompanyDedup.key(company, email).map(secrets::companyKeyHash).orElse(null)
                : null;
        Optional<Long> other = key == null ? Optional.empty() : repo.findCompanyByDedupKey(key);
        if (renamed) {
            lockCompanies(seen.companyId(), other, key);
        }
        ContactRow c = active(repo.lock(contactId));
        if (c.companyId() != seen.companyId()) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        long companyId = renamed ? company(c, company, market, key, other, now) : c.companyId();
        if (repo.updateProfile(c.id(), companyId, secrets.encrypt(name), secrets.encrypt(phone), market, language, now)
                == 0) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        return new ContactProfile(c.id(), name, email, phone, company, market, language);
    }

    private void lockCompanies(long own, Optional<Long> other, String key) {
        long first = other.map(o -> Math.min(o, own)).orElse(own);
        long second = other.map(o -> Math.max(o, own)).orElse(own);
        Optional<String> firstKey = repo.lockCompany(first);
        Optional<String> secondKey = second == first ? firstKey : repo.lockCompany(second);
        // 锁到手时那一家已经改名（去重键变了）：重来
        if (other.isPresent() && !(other.get() == first ? firstKey : secondKey).equals(Optional.of(key))) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    /** 调用方已锁公司与联系人行。 */
    private long company(
            ContactRow c, String name, String market, String key, Optional<Long> other, LocalDateTime now) {
        if (other.isPresent() && other.get() != c.companyId()) {
            return other.get();
        }
        // 去重键就是本公司（只是大小写或后缀写法不同）而公司不只本人：改写法不影响身份，也不动同事看到的名字
        if (repo.countContacts(c.companyId()) <= 1) {
            repo.renameCompany(c.companyId(), name, key, now);
            return c.companyId();
        }
        if (other.isPresent()) {
            return c.companyId();
        }
        long id = ids.nextId();
        repo.insertCompany(id, name, market, key, now);
        return id;
    }

    private static ContactRow active(Optional<ContactRow> c) {
        return c.filter(ContactRow::active).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
    }

    private ContactProfile view(ContactRow c) {
        return new ContactProfile(
                c.id(),
                secrets.decrypt(c.nameCipher()),
                secrets.decrypt(c.emailCipher()),
                secrets.decrypt(c.phoneCipher()),
                c.companyName(),
                c.market(),
                c.language());
    }
}
