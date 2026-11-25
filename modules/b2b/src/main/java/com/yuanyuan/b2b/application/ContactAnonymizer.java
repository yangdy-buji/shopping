package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.infrastructure.ContactPrivacyRepository;
import com.yuanyuan.b2b.infrastructure.ContactPrivacyRepository.FileRow;
import com.yuanyuan.b2b.infrastructure.ContactPrivacyRepository.MarketRow;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.events.b2b.ContactAnonymized;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 匿名化联系人（设计 22-B2B 贸易站 §6.4）。加锁顺序：公司（按 id）→ 联系人 → 商机。与提交询盘靠联系人行锁串行：
 * 提交先 touch 联系人，所以锁到之后看得到已提交的询盘，之后的提交会看到 ANONYMIZED。
 *
 * <p>零售的法律保留（user LegalHoldApi）按买家 id / 订单 / 工单登记，B2B 联系人的 id 与买家 id 不是同一套，对应不上，这里不查。
 */
@Service("b2bContactAnonymizer")
class ContactAnonymizer implements ContactPrivacyApi {

    private static final Logger log = LoggerFactory.getLogger(ContactAnonymizer.class);
    private static final int PURGE_BATCH = 200;
    private static final int LOCK_ROUNDS = 5;
    private static final int RETENTION_BATCH = 100;

    private final ContactPrivacyRepository repo;
    private final ContactRepository contacts;
    private final ObjectProvider<ObjectStorage> storage;
    private final B2bSettings settings;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    ContactAnonymizer(
            ContactPrivacyRepository repo,
            ContactRepository contacts,
            ObjectProvider<ObjectStorage> storage,
            B2bSettings settings,
            ApplicationEventPublisher events,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.repo = repo;
        this.contacts = contacts;
        this.storage = storage;
        this.settings = settings;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AnonymizeResult anonymize(long contactId) {
        try {
            return run(contactId, null);
        } catch (PessimisticLockingFailureException e) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    /** @param idleSince 留存任务用：锁住后联系人在这之后又有往来就不做（返回 null）；人工为 null */
    private AnonymizeResult run(long contactId, LocalDateTime idleSince) {
        List<Long> companies = repo.companyIds(contactId);
        if (companies.isEmpty()) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        companies.forEach(repo::lockCompany);
        ContactRow c = contacts.lock(contactId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        Set<Long> opportunities = lockOpportunities(contactId);
        if (!companies.containsAll(repo.companyIdsLocking(contactId))) {
            // 锁到之前又换了公司或提交了询盘：重来
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        if (idleSince != null && repo.activeSince(contactId, idleSince)) {
            return null;
        }
        LocalDateTime now = now();
        repo.deleteEmailChanges(contactId);
        repo.clearContact(contactId, now);
        repo.deleteTokens(contactId);
        int inquiries = repo.clearInquiries(contactId, now);
        int attachments = repo.claimAttachments(contactId, now);
        repo.clearOpportunities(opportunities, now);
        repo.clearQuotes(contactId, now);
        // 市场是统计维度，留着；访客填的自由文本，里面的邮箱、电话掩掉
        for (MarketRow m : repo.inquiryMarkets(contactId)) {
            String scrubbed = PiiMasker.scrub(m.market());
            if (!scrubbed.equals(m.market())) {
                repo.setInquiryMarket(m.id(), scrubbed);
            }
        }
        for (MarketRow m : repo.opportunityMarkets(contactId)) {
            String scrubbed = PiiMasker.scrub(m.market());
            if (!scrubbed.equals(m.market())) {
                repo.setOpportunityMarket(m.id(), scrubbed);
            }
        }
        for (long company : companies) {
            if (repo.companyUnused(company)) {
                repo.clearCompany(company, now);
            } else {
                repo.clearScaleNote(company, now);
            }
        }
        events.publishEvent(new ContactAnonymized(
                DomainEvent.newEventId(),
                String.valueOf(contactId),
                clock.instant(),
                contactId,
                // 留存到期：会话里还有别人（未匿名）的询盘就留给那位到期时清；人工的照清
                idleSince == null ? repo.chatSessionIds(contactId) : repo.chatSessionIdsWithoutOthers(contactId),
                idleSince == null ? ContactAnonymized.MANUAL : ContactAnonymized.RETENTION,
                B2bIdentity.CODE));
        return new AnonymizeResult(OpportunityService.anonymized(c), opportunities.size(), inquiries, attachments);
    }

    /** 锁住所涉商机，锁到之后再按当前读看一遍，又多了（合并、并入）就补锁；几轮还不稳定让调用方重来。 */
    private Set<Long> lockOpportunities(long contactId) {
        Set<Long> locked = repo.lockOpportunities(contactId);
        for (int i = 0; i < LOCK_ROUNDS; i++) {
            Set<Long> again = repo.lockOpportunities(contactId);
            if (locked.containsAll(again)) {
                return locked;
            }
            locked.addAll(again);
        }
        throw new BizException(B2bError.B2B_CONFLICT);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public int purgeFiles(long contactId) {
        return purge(contactId, false);
    }

    /** 每小时：匿名化时没删成的附件对象。按 id 走完全部，长期删不掉的不会堵住后面的。 */
    void purgePending() {
        purge(null, true);
    }

    private int purge(Long contactId, boolean job) {
        int failed = 0;
        long after = 0;
        while (true) {
            List<FileRow> files = repo.filesToPurge(contactId, after, PURGE_BATCH);
            for (FileRow f : files) {
                after = f.id();
                if (job) {
                    JobRound.item();
                }
                if (!purge(f)) {
                    failed++;
                    if (job) {
                        JobRound.itemFailed();
                    }
                }
            }
            if (files.size() < PURGE_BATCH) {
                return failed;
            }
        }
    }

    private boolean purge(FileRow f) {
        try {
            ObjectStorage st = storage.getIfAvailable();
            if (st == null) {
                throw new BizException(CommonError.COMMON_UNAVAILABLE);
            }
            st.delete(f.objectKey());
            repo.markFileDeleted(f.id(), now());
            return true;
        } catch (RuntimeException e) {
            log.warn(
                    "b2b anonymized attachment not deleted yet, will retry: id={}, cause={}",
                    f.id(),
                    e.getClass().getSimpleName());
            return false;
        }
    }

    /** 留存到期（{@code b2b.retention-months} 个月没有往来）的联系人，各自一个事务。返回匿名化个数。 */
    int retain() {
        LocalDateTime before = now().minusMonths(settings.retentionMonths());
        int done = 0;
        long after = 0;
        while (true) {
            List<Long> batch = repo.expired(before, after, RETENTION_BATCH);
            for (long id : batch) {
                after = id;
                JobRound.item();
                try {
                    if (tx.execute(st -> run(id, before)) != null) {
                        done++;
                        purgeFiles(id);
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn(
                            "b2b retention failed: contact={}, cause={}",
                            id,
                            e.getClass().getSimpleName());
                }
            }
            if (batch.size() < RETENTION_BATCH) {
                break;
            }
        }
        if (done > 0) {
            log.info("b2b retention anonymized {} contacts", done);
        }
        return done;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
