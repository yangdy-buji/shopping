package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.CompanyAdminApi;
import com.yuanyuan.b2b.api.ContactDiffField;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAdminApi.StaffRef;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.domain.CompanyDedup;
import com.yuanyuan.b2b.domain.CompanyWebsite;
import com.yuanyuan.b2b.infrastructure.CompanyRepository;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.Company;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.ContactItemRow;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.DiffRow;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.Filter;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.ListRow;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.OpportunityRow;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.EmailChangeRepository;
import com.yuanyuan.b2b.infrastructure.EmailChangeRepository.Change;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.pii.PiiType;
import com.yuanyuan.events.b2b.ContactEmailChanged;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 后台采购商。加锁顺序：公司（按 id 升序）→ 联系人 → 询盘行，与提交询盘、本人改资料、合并、匿名化一致。
 * 先按普通读判可见与归属，再加锁，锁后的版本与内容以锁到的行为准。
 */
@Service("b2bCompanyService")
class CompanyService implements CompanyAdminApi {

    static final int SCALE_NOTE = 300;
    private static final int MAX_ROWS = 200;

    private final CompanyRepository repo;
    private final ContactRepository contacts;
    private final ContactCompanies companies;
    private final ContactAccess access;
    private final ContactDiffs diffs;
    private final EmailChangeRepository emailChanges;
    private final OpportunityRepository opportunities;
    private final StaffDirectory staff;
    private final B2bSecrets secrets;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    CompanyService(
            CompanyRepository repo,
            ContactRepository contacts,
            ContactCompanies companies,
            ContactAccess access,
            ContactDiffs diffs,
            EmailChangeRepository emailChanges,
            OpportunityRepository opportunities,
            StaffDirectory staff,
            B2bSecrets secrets,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.repo = repo;
        this.contacts = contacts;
        this.companies = companies;
        this.access = access;
        this.diffs = diffs;
        this.emailChanges = emailChanges;
        this.opportunities = opportunities;
        this.staff = staff;
        this.secrets = secrets;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public PageResult<CompanyRow> search(CompanyQuery q, B2bViewer viewer, PageQuery page) {
        Filter f = new Filter(
                B2bFields.line("keyword", q.keyword(), B2bFields.COMPANY, false),
                B2bFields.line("market", q.market(), B2bFields.MARKET, false),
                q.openOnly(),
                q.mine(),
                viewer.lead(),
                viewer.staffId());
        List<ListRow> rows = repo.search(f, page.size(), page.offset());
        Map<Long, Long> counts =
                repo.contactCounts(rows.stream().map(ListRow::id).toList(), viewer.lead(), viewer.staffId());
        return PageResult.of(
                rows.stream()
                        .map(r -> new CompanyRow(
                                r.id(),
                                r.name(),
                                r.market(),
                                r.website(),
                                r.scaleNote(),
                                counts.getOrDefault(r.id(), 0L),
                                r.opportunityCount(),
                                instant(r.lastActivityAt()),
                                r.version()))
                        .toList(),
                repo.count(f),
                page);
    }

    @Override
    @Transactional(readOnly = true)
    public CompanyDetail get(long companyId, B2bViewer viewer) {
        Company k = repo.find(companyId).orElseThrow(CompanyService::notFound);
        List<OpportunityRow> opps = repo.opportunities(companyId, viewer.lead(), viewer.staffId(), MAX_ROWS);
        if (opps.isEmpty() && !viewer.lead()) {
            throw notFound();
        }
        Map<Long, String> names = staff.names();
        List<ContactItem> items = contactItems(companyId, viewer);
        Set<Long> editable = items.stream()
                .filter(ContactItem::editable)
                .map(ContactItem::contactId)
                .collect(Collectors.toSet());
        return new CompanyDetail(
                k.id(),
                k.version(),
                k.name().isBlank() ? null : k.name(),
                k.market(),
                k.website(),
                k.scaleNote(),
                k.anonymized(),
                !k.anonymized() && access.companyEditable(companyId, viewer),
                instant(k.createdAt()),
                items,
                opps.stream()
                        .map(o -> new OpportunityItem(
                                o.opportunityNo(),
                                OpportunityStatus.valueOf(o.status()),
                                OpportunityQueue.valueOf(o.queue()),
                                InquiryType.valueOf(o.type()),
                                o.ownerId() == null
                                        ? null
                                        : new StaffRef(
                                                o.ownerId(),
                                                names.getOrDefault(o.ownerId(), String.valueOf(o.ownerId()))),
                                o.market(),
                                instant(o.lastActivityAt()),
                                instant(o.createdAt())))
                        .toList(),
                repo.inquiries(companyId, viewer.lead(), viewer.staffId(), MAX_ROWS).stream()
                        .map(i -> new InquiryItem(
                                i.inquiryNo(),
                                i.opportunityNo(),
                                i.contactId(),
                                InquirySource.valueOf(i.source()),
                                InquiryType.valueOf(i.type()),
                                i.submittedSignedIn(),
                                List.copyOf(ContactDiff.read(secrets.decrypt(i.contactDiffCipher()))
                                        .keySet()),
                                editable.contains(i.contactId())
                                        && (viewer.lead() || (i.ownerId() != null && i.ownerId() == viewer.staffId())),
                                instant(i.createdAt())))
                        .toList());
    }

    private List<ContactItem> contactItems(long companyId, B2bViewer viewer) {
        List<ContactItemRow> rows = repo.contacts(companyId, viewer.lead(), viewer.staffId());
        Map<Long, LocalDateTime> revertable = viewer.lead()
                ? emailChanges.revertable(
                        rows.stream().map(ContactItemRow::id).toList(), now().minus(EmailChanges.REVERT_WINDOW))
                : Map.of();
        return rows.stream()
                .map(c -> {
                    boolean anonymized = "ANONYMIZED".equals(c.status());
                    LocalDateTime changedAt = revertable.get(c.id());
                    return new ContactItem(
                            c.id(),
                            c.version(),
                            "ACTIVE".equals(c.status()),
                            anonymized,
                            PiiMasker.mask(secrets.decrypt(c.nameCipher()), PiiType.NAME),
                            PiiMasker.mask(secrets.decrypt(c.emailCipher()), PiiType.EMAIL),
                            PiiMasker.mask(secrets.decrypt(c.phoneCipher()), PiiType.PHONE),
                            c.market(),
                            c.language(),
                            instant(c.lastActivityAt()),
                            c.opportunityNo(),
                            !anonymized && access.contactEditable(c.id(), viewer),
                            changedAt == null ? null : instant(changedAt.plus(EmailChanges.REVERT_WINDOW)));
                })
                .toList();
    }

    // ---------------------------------------------------------------- 公司

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<String> updateCompany(long companyId, CompanyEdit edit, B2bViewer viewer) {
        access.requireCompany(companyId, viewer, false);
        String name = B2bFields.line("name", edit.name(), B2bFields.COMPANY, true);
        String market = B2bFields.line("market", edit.market(), B2bFields.MARKET, false);
        String website = website(edit.website());
        String scaleNote = B2bFields.text("scaleNote", edit.scaleNote(), SCALE_NOTE, false);
        return conflicting(() -> {
            Company k = repo.lock(companyId).orElseThrow(CompanyService::notFound);
            access.requireCompany(companyId, viewer, true);
            if (k.anonymized()) {
                throw new BizException(B2bError.B2B_CONTACT_ANONYMIZED);
            }
            OpportunityAccess.requireVersion(k.version(), edit.version());
            Set<String> changed = new LinkedHashSet<>();
            changed(changed, "name", k.name(), name);
            changed(changed, "market", k.market(), market);
            changed(changed, "website", k.website(), website);
            changed(changed, "scaleNote", k.scaleNote(), scaleNote);
            if (changed.isEmpty()) {
                return changed;
            }
            String key = k.dedupKey();
            if (changed.contains("name")) {
                key = renamedKey(k, name);
                if (key != null
                        && contacts.findCompanyByDedupKey(key)
                                .filter(o -> o != companyId)
                                .isPresent()) {
                    throw companyExists(viewer);
                }
            }
            try {
                OpportunityAccess.changed(
                        repo.update(companyId, k.version(), name, market, website, scaleNote, key, now()));
            } catch (DuplicateKeyException e) {
                throw companyExists(viewer);
            }
            return changed;
        });
    }

    /** 撞到的那家业务员可能看不到：不告诉他有这么一家。 */
    private static BizException companyExists(B2bViewer viewer) {
        return new BizException(viewer.lead() ? B2bError.B2B_COMPANY_EXISTS : B2bError.B2B_CONFLICT);
    }

    /** 去重键里的域名取自联系人的邮箱：与原来的键对得上的那位优先，没有就取第一个算得出键的（免费邮箱算不出，不参与去重）。 */
    private String renamedKey(Company k, String name) {
        List<String> emails = contacts.ofCompany(k.id()).stream()
                .map(c -> secrets.decrypt(c.emailCipher()))
                .filter(Objects::nonNull)
                .toList();
        Optional<String> same = k.dedupKey() == null
                ? Optional.empty()
                : emails.stream()
                        .filter(e -> k.dedupKey().equals(key(k.name(), e)))
                        .findFirst();
        return same.map(e -> key(name, e))
                .or(() -> emails.stream()
                        .map(e -> key(name, e))
                        .filter(Objects::nonNull)
                        .findFirst())
                .orElse(null);
    }

    private String key(String name, String email) {
        return CompanyDedup.key(name, email).map(secrets::companyKeyHash).orElse(null);
    }

    private static String website(String raw) {
        String s = B2bFields.line("website", raw, CompanyWebsite.MAX, false);
        return s == null ? null : CompanyWebsite.normalize(s).orElseThrow(() -> B2bFields.invalid("website"));
    }

    // ---------------------------------------------------------------- 联系人

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<String> correctContact(long contactId, ContactEdit edit, B2bViewer viewer) {
        access.requireContact(contactId, viewer, false);
        String name = edit.name() == null ? null : B2bFields.line("name", edit.name(), B2bFields.NAME, true);
        String phone = B2bFields.line("phone", edit.phone(), B2bFields.PHONE, false);
        String language = edit.language() == null ? null : B2bFields.language(edit.language());
        return conflicting(() -> {
            ContactRow c = lockContact(contactId, edit.version(), viewer);
            String oldName = secrets.decrypt(c.nameCipher());
            String oldPhone = secrets.decrypt(c.phoneCipher());
            String newName = name == null ? oldName : name;
            String newPhone = edit.phone() == null ? oldPhone : phone;
            String newLanguage = language == null ? c.language() : language;
            Set<String> changed = new LinkedHashSet<>();
            changed(changed, "name", oldName, newName);
            changed(changed, "phone", oldPhone, newPhone);
            changed(changed, "language", c.language(), newLanguage);
            if (changed.isEmpty()) {
                return changed;
            }
            LocalDateTime now = now();
            OpportunityAccess.changed(contacts.correctProfile(
                    c.id(),
                    c.version(),
                    c.companyId(),
                    secrets.encrypt(newName),
                    secrets.encrypt(newPhone),
                    newLanguage,
                    now));
            diffs.prune(
                    c.id(),
                    new ContactDiff.Profile(newName, secrets.decrypt(c.emailCipher()), newPhone, c.companyName()),
                    now);
            recorded(c.id(), "PROFILE", changed, viewer, now);
            return changed;
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void correctEmail(long contactId, int version, String email, B2bViewer viewer) {
        if (!viewer.lead()) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
        String normalized = B2bFields.email(email);
        conflicting(() -> {
            ContactRow c = lockWithCompany(contactId, version, viewer);
            String old = secrets.decrypt(c.emailCipher());
            if (normalized.equals(old)) {
                throw B2bFields.invalid("email");
            }
            // 锁到之后才取时间：作废的、代次加一的都在此前签发、登录
            LocalDateTime now = now();
            long changeId = ids.nextId();
            emailChanges.insert(
                    changeId,
                    c.id(),
                    c.emailCipher(),
                    secrets.emailHash(old),
                    secrets.emailHash(normalized),
                    c.status(),
                    c.verifiedAt(),
                    viewer.staffId(),
                    now);
            changeEmail(c, normalized, secrets.encrypt(normalized), "UNVERIFIED", null, now);
            recorded(c.id(), "EMAIL", Set.of("email"), viewer, now);
            events.publishEvent(new ContactEmailChanged(
                    DomainEvent.newEventId(),
                    String.valueOf(contactId),
                    clock.instant(),
                    contactId,
                    changeId,
                    viewer.staffId(),
                    B2bIdentity.CODE));
            return null;
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void revertEmail(long contactId, int version, B2bViewer viewer) {
        if (!viewer.lead()) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
        conflicting(() -> {
            ContactRow c = lockWithCompany(contactId, version, viewer);
            LocalDateTime now = now();
            Change change = emailChanges
                    .lockRevertable(c.id(), now.minus(EmailChanges.REVERT_WINDOW))
                    .orElseThrow(() -> new BizException(B2bError.B2B_ACTION_NOT_ALLOWED));
            OpportunityAccess.changed(emailChanges.markReverted(change.id(), viewer.staffId(), now));
            changeEmail(
                    c,
                    secrets.decrypt(change.oldEmailCipher()),
                    change.oldEmailCipher(),
                    change.oldStatus(),
                    change.oldVerifiedAt(),
                    now);
            recorded(c.id(), "EMAIL_REVERT", Set.of("email"), viewer, now);
            return null;
        });
    }

    /** 先锁公司再锁联系人；锁到之前又换了公司的让调用方重试。 */
    private ContactRow lockWithCompany(long contactId, int version, B2bViewer viewer) {
        ContactRow seen = contacts.find(contactId).orElseThrow(CompanyService::notFound);
        repo.lock(seen.companyId());
        ContactRow c = lockContact(contactId, version, viewer);
        if (c.companyId() != seen.companyId()) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        return c;
    }

    /** 换邮箱：踢会话、作废链接、公司去重键与差异跟着走。调用方已锁公司与联系人。 */
    private void changeEmail(
            ContactRow c, String email, byte[] cipher, String status, LocalDateTime verifiedAt, LocalDateTime now) {
        try {
            OpportunityAccess.changed(contacts.changeEmail(
                    c.id(), c.version(), secrets.emailHash(email), cipher, status, verifiedAt, now));
        } catch (DuplicateKeyException e) {
            throw new BizException(B2bError.B2B_EMAIL_TAKEN);
        }
        contacts.voidTokens(c.id(), now);
        rekeyCompany(c, email, now);
        diffs.prune(
                c.id(),
                new ContactDiff.Profile(
                        secrets.decrypt(c.nameCipher()), email, secrets.decrypt(c.phoneCipher()), c.companyName()),
                now);
    }

    /** 公司只有本人：去重键跟着新邮箱的域名走。与另一家撞了就不参与去重（不自动并公司）。调用方已锁公司。 */
    private void rekeyCompany(ContactRow c, String email, LocalDateTime now) {
        Company k = repo.lock(c.companyId()).orElse(null);
        if (k == null || k.anonymized() || contacts.countContacts(k.id()) > 1) {
            return;
        }
        String key = key(k.name(), email);
        if (Objects.equals(key, k.dedupKey())) {
            return;
        }
        boolean taken = key != null
                && contacts.findCompanyByDedupKey(key).filter(o -> o != k.id()).isPresent();
        try {
            repo.setDedupKey(k.id(), taken ? null : key, now);
        } catch (DuplicateKeyException e) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<String> adoptDiff(
            long contactId, int version, String inquiryNo, Set<ContactDiffField> fields, B2bViewer viewer) {
        access.requireContact(contactId, viewer, false);
        if (fields.isEmpty()) {
            throw B2bFields.invalid("fields");
        }
        return conflicting(() -> {
            ContactRow seen = contacts.find(contactId).orElseThrow(CompanyService::notFound);
            DiffRow peek = diff(repo.diffs(contactId), inquiryNo, viewer);
            ContactCompanies.Change change = null;
            if (fields.contains(ContactDiffField.COMPANY)) {
                change = companies.lock(seen, value(diffs.read(peek), ContactDiffField.COMPANY));
            }
            ContactRow c = lockContact(contactId, version, viewer);
            if (c.companyId() != seen.companyId() || c.sessionEpoch() != seen.sessionEpoch()) {
                throw new BizException(B2bError.B2B_CONFLICT);
            }
            Map<String, String> diff = diffs.read(diff(repo.diffsLocking(contactId), inquiryNo, viewer));
            Set<String> adopted = new LinkedHashSet<>();
            for (ContactDiffField f : ContactDiffField.values()) {
                if (fields.contains(f)) {
                    value(diff, f);
                    adopted.add(f.key());
                }
            }
            String name = fields.contains(ContactDiffField.CONTACT_NAME)
                    ? value(diff, ContactDiffField.CONTACT_NAME)
                    : secrets.decrypt(c.nameCipher());
            String phone = fields.contains(ContactDiffField.PHONE)
                    ? value(diff, ContactDiffField.PHONE)
                    : secrets.decrypt(c.phoneCipher());
            if (change != null && !change.name().equals(value(diff, ContactDiffField.COMPANY))) {
                throw new BizException(B2bError.B2B_CONFLICT);
            }
            LocalDateTime now = now();
            if (change != null && contacts.countContacts(c.companyId()) <= 1) {
                // 只有本人一个联系人会直接改公司名：公司也得能改
                access.requireCompany(c.companyId(), viewer, true);
            }
            long companyId = change == null ? c.companyId() : companies.apply(c, change, c.market(), now);
            OpportunityAccess.changed(contacts.correctProfile(
                    c.id(), c.version(), companyId, secrets.encrypt(name), secrets.encrypt(phone), c.language(), now));
            if (companyId != c.companyId()) {
                companies.released(c.companyId(), now);
            }
            diffs.prune(
                    c.id(),
                    new ContactDiff.Profile(
                            name,
                            secrets.decrypt(c.emailCipher()),
                            phone,
                            change == null ? c.companyName() : change.name()),
                    now);
            recorded(c.id(), "ADOPT", adopted, viewer, now);
            return adopted;
        });
    }

    /** 这条询盘的差异；不是本人的、没有差异的、商机看不到的一律未找到；只有未分派的不能采纳。 */
    private DiffRow diff(List<DiffRow> rows, String inquiryNo, B2bViewer viewer) {
        DiffRow r = rows.stream()
                .filter(x -> x.inquiryNo().equals(inquiryNo))
                .findFirst()
                .orElseThrow(CompanyService::notFound);
        long owner = repo.ownerOf(r.opportunityId()).orElseThrow(CompanyService::notFound);
        if (!viewer.lead() && owner != viewer.staffId()) {
            throw owner == 0 ? new BizException(B2bError.B2B_ACTION_NOT_ALLOWED) : notFound();
        }
        return r;
    }

    private static String value(Map<String, String> diff, ContactDiffField f) {
        String v = diff.get(f.key());
        if (v == null) {
            throw B2bFields.invalid("fields");
        }
        return v;
    }

    /** 联系人所涉商机的时间线各记一条：只有动作与字段名。 */
    private void recorded(long contactId, String action, Set<String> fields, B2bViewer viewer, LocalDateTime now) {
        String meta = B2bJson.JSON.writeValueAsString(
                new TreeMap<>(Map.of("action", action, "fields", String.join(",", fields))));
        for (long id : repo.opportunitiesOfContact(contactId)) {
            opportunities.insertEvent(
                    ids.nextId(), id, "CONTACT", "STAFF", viewer.staffId(), contactId, null, null, meta, null, now);
        }
    }

    /** 锁住联系人，再按当前读判一次归属（之前的普通读可能是旧快照）。 */
    private ContactRow lockContact(long contactId, int version, B2bViewer viewer) {
        ContactRow c = contacts.lock(contactId).orElseThrow(CompanyService::notFound);
        access.requireContact(contactId, viewer, true);
        if (c.anonymized()) {
            throw new BizException(B2bError.B2B_CONTACT_ANONYMIZED);
        }
        OpportunityAccess.requireVersion(c.version(), version);
        return c;
    }

    // ---------------------------------------------------------------- 辅助

    /** 锁没等到、与别人同时建了同一家公司：让调用方刷新重试。 */
    private static <T> T conflicting(Supplier<T> work) {
        try {
            return work.get();
        } catch (DuplicateKeyException | PessimisticLockingFailureException e) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    private static void changed(Set<String> out, String field, String before, String after) {
        if (!Objects.equals(before == null || before.isEmpty() ? null : before, after)) {
            out.add(field);
        }
    }

    private static BizException notFound() {
        return new BizException(B2bError.B2B_NOT_FOUND);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }
}
