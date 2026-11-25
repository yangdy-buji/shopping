package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.BizException;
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
    private final ContactCompanies companies;
    private final ContactDiffs diffs;
    private final Clock clock;

    ContactService(
            ContactRepository repo, B2bSecrets secrets, ContactCompanies companies, ContactDiffs diffs, Clock clock) {
        this.repo = repo;
        this.secrets = secrets;
        this.companies = companies;
        this.diffs = diffs;
        this.clock = clock;
    }

    @Override
    public boolean isActive(long contactId) {
        return repo.status(contactId).filter("ACTIVE"::equals).isPresent();
    }

    @Override
    public boolean sessionValid(long contactId, int sessionEpoch) {
        return repo.activeSessionEpoch(contactId).filter(e -> e == sessionEpoch).isPresent();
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

    private ContactProfile update(
            long contactId,
            String name,
            String phone,
            String company,
            String market,
            String language,
            LocalDateTime now) {
        ContactRow seen = active(repo.find(contactId));
        boolean renamed = !company.equals(seen.companyName());
        ContactCompanies.Change change = renamed ? companies.lock(seen, company) : null;
        ContactRow c = active(repo.lock(contactId));
        if (c.companyId() != seen.companyId() || c.sessionEpoch() != seen.sessionEpoch()) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        long companyId = renamed ? companies.apply(c, change, market, now) : c.companyId();
        if (repo.updateProfile(c.id(), companyId, secrets.encrypt(name), secrets.encrypt(phone), market, language, now)
                == 0) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        if (companyId != c.companyId()) {
            companies.released(c.companyId(), now);
        }
        String email = secrets.decrypt(c.emailCipher());
        diffs.prune(c.id(), new ContactDiff.Profile(name, email, phone, company), now);
        return new ContactProfile(c.id(), name, email, phone, company, market, language);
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
