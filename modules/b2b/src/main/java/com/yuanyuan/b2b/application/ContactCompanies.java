package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.domain.CompanyDedup;
import com.yuanyuan.b2b.infrastructure.ContactPrivacyRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 联系人换公司名（本人改资料、后台采纳询盘里的公司名共用）：公司只有本人一个联系人就改名，否则改挂到按去重键找到或新建的另一家，不影响同事。
 * 加锁顺序：公司（按 id 升序）→ 联系人，与提交询盘时“加入已有公司”一致：改名与加入同一公司串行。
 */
@Component
class ContactCompanies {

    private final ContactRepository repo;
    private final B2bSecrets secrets;
    private final IdGenerator ids;
    private final ContactPrivacyRepository privacy;

    ContactCompanies(ContactRepository repo, B2bSecrets secrets, IdGenerator ids, ContactPrivacyRepository privacy) {
        this.privacy = privacy;
        this.repo = repo;
        this.secrets = secrets;
        this.ids = ids;
    }

    /** 已锁好的换名：{@link #apply} 在锁住联系人之后调。 */
    record Change(String name, String key, Optional<Long> other) {}

    /** 锁公司；在锁联系人之前调。 */
    Change lock(ContactRow seen, String name) {
        String key = CompanyDedup.key(name, secrets.decrypt(seen.emailCipher()))
                .map(secrets::companyKeyHash)
                .orElse(null);
        Optional<Long> other = key == null ? Optional.empty() : repo.findCompanyByDedupKey(key);
        long own = seen.companyId();
        long first = other.map(o -> Math.min(o, own)).orElse(own);
        long second = other.map(o -> Math.max(o, own)).orElse(own);
        Optional<String> firstKey = repo.lockCompany(first);
        Optional<String> secondKey = second == first ? firstKey : repo.lockCompany(second);
        // 锁到手时那一家已经改名（去重键变了）：重来
        if (other.isPresent() && !(other.get() == first ? firstKey : secondKey).equals(Optional.of(key))) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        return new Change(name, key, other);
    }

    /**
     * 联系人已改挂走（联系人行已更新）：原公司没有人了就清规模备注；连询盘也没有别人的就整家清——之后的留存、匿名化都走不到它。
     */
    void released(long companyId, LocalDateTime now) {
        if (privacy.companyContacts(companyId) > 0) {
            return;
        }
        if (privacy.companyUnused(companyId)) {
            privacy.clearCompany(companyId, now);
        } else {
            privacy.clearScaleNote(companyId, now);
        }
    }

    /** 返回联系人应挂的公司。调用方已锁公司与联系人行。 */
    long apply(ContactRow c, Change change, String market, LocalDateTime now) {
        Optional<Long> other = change.other();
        if (other.isPresent() && other.get() != c.companyId()) {
            return other.get();
        }
        // 去重键就是本公司（只是大小写或后缀写法不同）而公司不只本人：改写法不影响身份，也不动同事看到的名字
        if (repo.countContacts(c.companyId()) <= 1) {
            repo.renameCompany(c.companyId(), change.name(), change.key(), now);
            return c.companyId();
        }
        if (other.isPresent()) {
            return c.companyId();
        }
        long id = ids.nextId();
        repo.insertCompany(id, change.name(), market, change.key(), now);
        return id;
    }
}
