package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.CompanyRepository;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.DiffRow;
import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 资料改了（本人改、后台更正、采纳）：各询盘里与新资料一致的项不再算差异。 */
@Component
class ContactDiffs {

    private final CompanyRepository repo;
    private final B2bSecrets secrets;

    ContactDiffs(CompanyRepository repo, B2bSecrets secrets) {
        this.repo = repo;
        this.secrets = secrets;
    }

    Map<String, String> read(DiffRow r) {
        return ContactDiff.read(secrets.decrypt(r.contactDiffCipher()));
    }

    /** 调用方已锁联系人。 */
    void prune(long contactId, ContactDiff.Profile profile, LocalDateTime now) {
        for (DiffRow r : repo.diffsLocking(contactId)) {
            Map<String, String> before = read(r);
            Map<String, String> after = ContactDiff.remaining(before, profile);
            if (!after.equals(before)) {
                repo.setDiff(r.id(), secrets.encrypt(ContactDiff.write(after)), now);
            }
        }
    }
}
