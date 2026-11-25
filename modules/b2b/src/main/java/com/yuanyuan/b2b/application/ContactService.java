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
        ContactRow c = repo.lock(cmd.contactId())
                .filter(ContactRow::active)
                .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        long companyId;
        try {
            companyId = company.equals(c.companyName())
                    ? c.companyId()
                    : company(c, company, market, secrets.decrypt(c.emailCipher()), now);
        } catch (DuplicateKeyException e) {
            // 同时有人用同一公司名建了公司：让前端重试，重试时能找到它
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        if (repo.updateProfile(c.id(), companyId, secrets.encrypt(name), secrets.encrypt(phone), market, language, now)
                == 0) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        return new ContactProfile(c.id(), name, secrets.decrypt(c.emailCipher()), phone, company, market, language);
    }

    private long company(ContactRow c, String name, String market, String email, LocalDateTime now) {
        String key = CompanyDedup.key(name, email).map(secrets::companyKeyHash).orElse(null);
        Optional<Long> other = key == null ? Optional.empty() : repo.findCompanyByDedupKey(key);
        boolean own = repo.lockCompanyAndCountContacts(c.companyId()) <= 1;
        if (other.isPresent() && other.get() != c.companyId()) {
            return other.get();
        }
        // 去重键就是本公司（只是大小写或后缀写法不同）而公司不只本人：改写法不影响身份，也不动同事看到的名字
        if (own) {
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
