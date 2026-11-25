package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.InquiryApi.InquiryAttachment;
import com.yuanyuan.b2b.api.InquiryApi.InquiryItem;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.ItemRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.EventRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Filter;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.InquiryRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.ViewRow;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.QuoteRepository;
import com.yuanyuan.b2b.infrastructure.QuoteRepository.VersionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.pii.PiiType;
import com.yuanyuan.events.b2b.OpportunityAssigned;
import com.yuanyuan.events.b2b.OpportunityStatusChanged;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * 后台商机。写方法都先锁商机行再判可见、动作、版本（{@link OpportunityAccess}），更新再按 version 条件更新。
 * 加锁顺序：公司 → 联系人 → 原商机 → 保留商机 → 报价。
 */
@Service("b2bOpportunityService")
class OpportunityService implements OpportunityAdminApi {

    static final int REASON = 500;
    static final int NOTE = 4000;
    static final int TRANSFER_NOTE = 1000;
    private static final int MAX_DUPLICATES = 20;
    private static final int MAX_FOLLOW_AHEAD_YEARS = 2;
    private static final int EXPORT_BATCH = 500;
    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {};

    private final OpportunityAdminRepository repo;
    private final OpportunityRepository opportunities;
    private final OpportunityAccess access;
    private final InquiryRepository inquiries;
    private final InquiryService inquiryService;
    private final ContactRepository contacts;
    private final ContactAccess contactAccess;
    private final AttachmentRepository attachments;
    private final QuoteRepository quotes;
    private final QuoteService quoteService;
    private final StaffDirectory staff;
    private final B2bSecrets secrets;
    private final B2bSettings settings;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OpportunityService(
            OpportunityAdminRepository repo,
            OpportunityRepository opportunities,
            OpportunityAccess access,
            InquiryRepository inquiries,
            InquiryService inquiryService,
            ContactRepository contacts,
            ContactAccess contactAccess,
            AttachmentRepository attachments,
            QuoteRepository quotes,
            QuoteService quoteService,
            StaffDirectory staff,
            B2bSecrets secrets,
            B2bSettings settings,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.repo = repo;
        this.opportunities = opportunities;
        this.access = access;
        this.inquiries = inquiries;
        this.inquiryService = inquiryService;
        this.contacts = contacts;
        this.contactAccess = contactAccess;
        this.attachments = attachments;
        this.quotes = quotes;
        this.quoteService = quoteService;
        this.staff = staff;
        this.secrets = secrets;
        this.settings = settings;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public PageResult<OpportunityRow> search(OpportunityQuery query, B2bViewer viewer, PageQuery page) {
        Filter f = filter(query, viewer);
        return PageResult.of(rows(repo.search(f, page.size(), page.offset())), repo.count(f), page);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExportRow> export(OpportunityQuery query, B2bViewer viewer, int limit, boolean plainContact) {
        Filter f = filter(query, viewer);
        List<ViewRow> all = new ArrayList<>();
        while (all.size() < limit) {
            ViewRow last = all.isEmpty() ? null : all.getLast();
            int size = Math.min(EXPORT_BATCH, limit - all.size());
            List<ViewRow> batch =
                    repo.scan(f, last == null ? null : last.createdAt(), last == null ? 0 : last.id(), size);
            all.addAll(batch);
            if (batch.size() < size) {
                break;
            }
        }
        Map<Long, Integer> counts =
                repo.inquiryCounts(all.stream().map(ViewRow::id).toList());
        List<OpportunityRow> rows = rows(all);
        List<ExportRow> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            ViewRow v = all.get(i);
            String name = secrets.decrypt(v.nameCipher());
            String email = secrets.decrypt(v.emailCipher());
            String phone = secrets.decrypt(v.phoneCipher());
            out.add(new ExportRow(
                    rows.get(i),
                    plainContact ? name : PiiMasker.mask(name, PiiType.NAME),
                    plainContact ? email : PiiMasker.mask(email, PiiType.EMAIL),
                    plainContact ? phone : PiiMasker.mask(phone, PiiType.PHONE),
                    // 员工写的自由文本，可能带联系方式：只随明文导出
                    plainContact ? v.closeReason() : null,
                    counts.getOrDefault(v.id(), 0)));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> todoCounts(B2bViewer viewer) {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put(
                B2bTodoCounts.OPPORTUNITY_NEW,
                repo.countNew(OpportunityQueue.SALES.name(), viewer.lead(), viewer.staffId()));
        out.put(B2bTodoCounts.FOLLOW_DUE, repo.countFollowDue(now(), viewer.lead(), viewer.staffId()));
        out.put(
                B2bTodoCounts.OTHER_INQUIRY,
                repo.countNew(OpportunityQueue.OTHER.name(), viewer.lead(), viewer.staffId()));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public OpportunityDetail get(String opportunityNo, B2bViewer viewer) {
        Row o = access.find(opportunityNo, viewer);
        ViewRow v = repo.view(o.opportunityNo()).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        Map<Long, String> names = staff.names();
        OpportunityStatus status = OpportunityAccess.status(o);
        Set<OpportunityAction> actions = access.actions(o, viewer);
        boolean canMove = actions.contains(OpportunityAction.ADVANCE);
        List<InquiryRow> rows = repo.inquiries(o.id());
        List<ContactCard> contactCards = contactCards(o, rows, viewer);
        return new OpportunityDetail(
                o.opportunityNo(),
                o.version(),
                status,
                OpportunityQueue.valueOf(o.queue()),
                InquiryType.valueOf(o.type()),
                InquirySource.valueOf(o.source()),
                o.companyId(),
                blankToNull(v.companyName()),
                o.market(),
                o.categoryId(),
                ref(o.ownerId(), names),
                instant(o.nextFollowAt()),
                followDue(status, o.nextFollowAt()),
                instant(o.firstFollowedAt()),
                o.closeReason(),
                instant(o.closedAt()),
                o.chatSessionId(),
                v.mergedNo(),
                repo.mergedFrom(o.id()),
                instant(o.lastActivityAt()),
                instant(o.createdAt()),
                actions,
                canMove ? OpportunityActionPolicy.targets(status, viewer.lead()) : List.of(),
                contactCards,
                inquiryCards(o, rows, contactCards, viewer),
                timeline(o.id(), names),
                quoteService.views(o, actions.contains(OpportunityAction.QUOTE)),
                viewer.lead()
                        ? repo.duplicates(o.id(), o.contactId(), o.companyId(), MAX_DUPLICATES).stream()
                                .map(d -> new Duplicate(
                                        d.opportunityNo(),
                                        blankToNull(d.companyName()),
                                        OpportunityStatus.valueOf(d.status()),
                                        d.contactId() == o.contactId(),
                                        instant(d.createdAt())))
                                .toList()
                        : List.of());
    }

    private List<ContactCard> contactCards(Row o, List<InquiryRow> rows, B2bViewer viewer) {
        Set<Long> contactIds = new LinkedHashSet<>();
        contactIds.add(o.contactId());
        rows.forEach(r -> contactIds.add(r.contactId()));
        List<ContactCard> out = new ArrayList<>();
        for (long id : contactIds) {
            contacts.find(id)
                    .ifPresent(c -> out.add(new ContactCard(
                            id,
                            c.version(),
                            id == o.contactId(),
                            c.active(),
                            anonymized(c),
                            !anonymized(c) && contactAccess.contactEditable(id, viewer),
                            PiiMasker.mask(secrets.decrypt(c.nameCipher()), PiiType.NAME),
                            PiiMasker.mask(secrets.decrypt(c.emailCipher()), PiiType.EMAIL),
                            PiiMasker.mask(secrets.decrypt(c.phoneCipher()), PiiType.PHONE),
                            blankToNull(c.companyName()),
                            c.market(),
                            c.language())));
        }
        return out;
    }

    private List<InquiryCard> inquiryCards(
            Row o, List<InquiryRow> rows, List<ContactCard> contactCards, B2bViewer viewer) {
        Set<Long> editable = contactCards.stream()
                .filter(ContactCard::editable)
                .map(ContactCard::contactId)
                .collect(Collectors.toSet());
        Map<Long, List<ItemRow>> items = inquiries
                .items(rows.stream().map(InquiryRow::id).toList())
                .stream()
                .collect(Collectors.groupingBy(ItemRow::inquiryId));
        return rows.stream()
                .map(r -> new InquiryCard(
                        r.inquiryNo(),
                        r.contactId(),
                        InquirySource.valueOf(r.source()),
                        InquiryType.valueOf(r.type()),
                        r.submittedSignedIn(),
                        r.market(),
                        secrets.decrypt(r.quantityNoteCipher()),
                        secrets.decrypt(r.messageCipher()),
                        secrets.decrypt(r.productNoteCipher()),
                        r.language(),
                        r.sourcePage(),
                        strings(r.utm()),
                        r.chatSessionId(),
                        List.copyOf(diff(r).keySet()),
                        r.contactDiffCipher() != null
                                && o.mergedInto() == null
                                && ContactAccess.adoptable(o.ownerId(), editable.contains(r.contactId()), viewer),
                        items.getOrDefault(r.id(), List.of()).stream()
                                .map(i -> new InquiryItem(i.slug(), i.refNo(), B2bJson.read(i.title())))
                                .toList(),
                        attachments.ofInquiry(r.id()).stream()
                                .map(a -> new InquiryAttachment(
                                        a.id(), secrets.decrypt(a.fileNameCipher()), a.sizeBytes()))
                                .toList(),
                        instant(r.createdAt())))
                .toList();
    }

    private List<TimelineItem> timeline(long opportunityId, Map<Long, String> names) {
        List<TimelineItem> out = new ArrayList<>();
        for (EventRow e : repo.events(opportunityId)) {
            out.add(new TimelineItem(
                    e.id(),
                    e.type(),
                    e.actorType(),
                    "STAFF".equals(e.actorType()) ? ref(e.actorId(), names) : null,
                    "ASSIGNED".equals(e.type()) ? ref(e.refId(), names) : null,
                    "ASSIGNED".equals(e.type()) ? null : e.refId(),
                    status(e.fromStatus()),
                    status(e.toStatus()),
                    strings(e.meta()),
                    secrets.decrypt(e.noteCipher()),
                    e.originNo(),
                    instant(e.createdAt())));
        }
        return out;
    }

    // ---------------------------------------------------------------- 动作

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void changeStatus(String opportunityNo, int version, OpportunityStatus to, String reason, B2bViewer viewer) {
        if (to == null) {
            throw B2bFields.invalid("status");
        }
        Row o = access.lock(opportunityNo, viewer);
        OpportunityStatus from = OpportunityAccess.status(o);
        if (from.closed()) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
        move(o, version, from, to, reason, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reopen(String opportunityNo, int version, String reason, B2bViewer viewer) {
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.REOPEN);
        move(o, version, OpportunityAccess.status(o), OpportunityStatus.FOLLOWING, reason, viewer);
    }

    private void move(
            Row o, int version, OpportunityStatus from, OpportunityStatus to, String reason, B2bViewer viewer) {
        access.require(o, viewer, OpportunityActionPolicy.actionOf(from, to));
        if (!OpportunityActionPolicy.canMove(from, to, viewer.lead())) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
        String text = B2bFields.text("reason", reason, REASON, OpportunityActionPolicy.reasonRequired(to));
        OpportunityAccess.requireVersion(o.version(), version);
        LocalDateTime now = now();
        OpportunityAccess.changed(repo.updateStatus(
                o.id(),
                version,
                to.name(),
                OpportunityActionPolicy.reasonRequired(to) ? text : null,
                to.closed() ? now : null,
                to.closed() ? null : o.nextFollowAt(),
                now));
        statusEvent(o, from, to, viewer.staffId(), text, now);
    }

    private void statusEvent(
            Row o, OpportunityStatus from, OpportunityStatus to, long operatorId, String note, LocalDateTime now) {
        opportunities.insertEvent(
                ids.nextId(),
                o.id(),
                "STATUS",
                "STAFF",
                operatorId,
                null,
                from.name(),
                to.name(),
                null,
                secrets.encrypt(note),
                now);
        events.publishEvent(new OpportunityStatusChanged(
                DomainEvent.newEventId(),
                o.opportunityNo(),
                clock.instant(),
                from.name(),
                to.name(),
                operatorId,
                B2bIdentity.CODE));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void claim(String opportunityNo, int version, B2bViewer viewer) {
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.CLAIM);
        OpportunityAccess.requireVersion(o.version(), version);
        assign(o, viewer.staffId(), viewer.staffId(), "CLAIM", null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void transfer(String opportunityNo, int version, long staffId, String note, B2bViewer viewer) {
        Roster roster = staff.roster();
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.TRANSFER);
        String text = B2bFields.text("note", note, TRANSFER_NOTE, false);
        if (o.ownerId() != null && o.ownerId() == staffId) {
            throw B2bFields.invalid("staffId");
        }
        if (roster.owner(staffId).isEmpty()) {
            throw new BizException(B2bError.B2B_STAFF_NOT_ASSIGNABLE);
        }
        OpportunityAccess.requireVersion(o.version(), version);
        assign(o, staffId, viewer.staffId(), "TRANSFER", text);
        if (staffId != viewer.staffId()) {
            events.publishEvent(new OpportunityAssigned(
                    DomainEvent.newEventId(),
                    o.opportunityNo(),
                    clock.instant(),
                    staffId,
                    viewer.staffId(),
                    B2bIdentity.CODE));
        }
    }

    private void assign(Row o, long staffId, long operatorId, String by, String note) {
        LocalDateTime now = now();
        OpportunityAccess.changed(repo.updateOwner(o.id(), o.version(), staffId, now));
        opportunities.insertEvent(
                ids.nextId(),
                o.id(),
                "ASSIGNED",
                "STAFF",
                operatorId,
                staffId,
                null,
                null,
                meta(Map.of("by", by)),
                secrets.encrypt(note),
                now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void addNote(String opportunityNo, String text, B2bViewer viewer) {
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.NOTE);
        String note = B2bFields.text("text", text, NOTE, true);
        LocalDateTime now = now();
        repo.followed(o.id(), now);
        opportunities.insertEvent(
                ids.nextId(),
                o.id(),
                "NOTE",
                "STAFF",
                viewer.staffId(),
                null,
                null,
                null,
                null,
                secrets.encrypt(note),
                now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void scheduleFollowUp(String opportunityNo, int version, Instant at, B2bViewer viewer) {
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.SCHEDULE_FOLLOW_UP);
        LocalDateTime now = now();
        LocalDateTime next =
                at == null ? null : LocalDateTime.ofInstant(at.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
        if (next != null && (!next.isAfter(now) || next.isAfter(now.plusYears(MAX_FOLLOW_AHEAD_YEARS)))) {
            throw B2bFields.invalid("nextFollowAt");
        }
        OpportunityAccess.requireVersion(o.version(), version);
        OpportunityAccess.changed(repo.updateFollowAt(o.id(), version, next, now));
        opportunities.insertEvent(
                ids.nextId(),
                o.id(),
                "FOLLOW_UP",
                "STAFF",
                viewer.staffId(),
                null,
                null,
                null,
                next == null ? null : meta(Map.of("nextFollowAt", instant(next).toString())),
                null,
                now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void merge(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer) {
        if (keepNo == null || keepNo.equals(sourceNo)) {
            throw B2bFields.invalid("sourceNo");
        }
        try {
            doMerge(keepNo, keepVersion, sourceNo, viewer);
        } catch (PessimisticLockingFailureException e) {
            // 两个人反方向合并同一对：让一方重试
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    private void doMerge(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer) {
        // 联系人 → 原商机 → 保留商机（与提交询盘、匿名化同一顺序）：锁住联系人就与匿名化、提交串行
        List<Long> contactIds = repo.contactIds(List.of(sourceNo, keepNo));
        contactIds.forEach(contacts::lock);
        Row source = access.lock(sourceNo, viewer);
        Row keep = access.lock(keepNo, viewer);
        access.require(keep, viewer, OpportunityAction.MERGE);
        OpportunityStatus sourceStatus = OpportunityAccess.status(source);
        if (!OpportunityActionPolicy.canBeMergedAway(sourceStatus, source.mergedInto() != null)) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
        OpportunityAccess.requireVersion(keep.version(), keepVersion);
        for (Row o : List.of(source, keep)) {
            if (!contactIds.contains(o.contactId()) || !contactIds.containsAll(repo.contactIdsLocking(o.id()))) {
                // 锁到之前又并进了别人的询盘：重来
                throw new BizException(B2bError.B2B_CONFLICT);
            }
        }
        LocalDateTime now = now();
        List<VersionRow> sourceQuotes = quotes.versionsLocking(source.id());
        List<VersionRow> keepQuotes = quotes.versionsLocking(keep.id());
        List<VersionRow> drafts =
                sourceQuotes.stream().filter(q -> "DRAFT".equals(q.status())).toList();
        if (!drafts.isEmpty() && keepQuotes.stream().anyMatch(q -> "DRAFT".equals(q.status()))) {
            throw new BizException(B2bError.B2B_QUOTE_DRAFT_EXISTS);
        }
        int max = 0;
        for (List<VersionRow> l : List.of(sourceQuotes, keepQuotes)) {
            for (VersionRow q : l) {
                max = Math.max(max, q.versionNo());
            }
        }
        for (VersionRow d : drafts) {
            quotes.moveDraft(d.id(), keep.id(), ++max, now);
        }
        repo.moveEvents(source.id(), keep.id());
        repo.moveInquiries(source.id(), keep.id(), now);
        repo.repointMerged(source.id(), keep.id(), now);
        OpportunityAccess.changed(repo.markMerged(source.id(), source.version(), keep.id(), now));
        boolean toSales = OpportunityQueue.SALES.name().equals(source.queue())
                && OpportunityQueue.OTHER.name().equals(keep.queue());
        OpportunityStatus keepStatus = OpportunityAccess.status(keep);
        boolean quoted =
                Stream.concat(sourceQuotes.stream(), keepQuotes.stream()).anyMatch(q -> "SENT".equals(q.status()));
        OpportunityStatus merged = quoted ? OpportunityActionPolicy.afterQuoteSent(keepStatus) : keepStatus;
        OpportunityAccess.changed(repo.absorb(
                keep.id(),
                keep.version(),
                source,
                toSales ? source.queue() : keep.queue(),
                toSales ? source.type() : keep.type(),
                merged.name(),
                now));
        if (toSales) {
            opportunities.insertEvent(
                    ids.nextId(),
                    keep.id(),
                    "QUEUE",
                    "STAFF",
                    viewer.staffId(),
                    null,
                    null,
                    null,
                    meta(Map.of("from", keep.queue(), "to", source.queue(), "by", "MERGE")),
                    null,
                    now);
        }
        if (keep.ownerId() == null && source.ownerId() != null) {
            opportunities.insertEvent(
                    ids.nextId(),
                    keep.id(),
                    "ASSIGNED",
                    "STAFF",
                    viewer.staffId(),
                    source.ownerId(),
                    null,
                    null,
                    meta(Map.of("by", "MERGE")),
                    null,
                    now);
        }
        if (merged != keepStatus) {
            statusEvent(keep, keepStatus, merged, viewer.staffId(), null, now);
        }
        opportunities.insertEvent(
                ids.nextId(),
                keep.id(),
                "MERGED",
                "STAFF",
                viewer.staffId(),
                source.id(),
                null,
                null,
                meta(Map.of("from", source.opportunityNo())),
                null,
                now);
        opportunities.insertEvent(
                ids.nextId(),
                source.id(),
                "MERGED",
                "STAFF",
                viewer.staffId(),
                keep.id(),
                sourceStatus.name(),
                OpportunityStatus.INVALID.name(),
                meta(Map.of("into", keep.opportunityNo())),
                null,
                now);
        if (sourceStatus != OpportunityStatus.INVALID) {
            events.publishEvent(new OpportunityStatusChanged(
                    DomainEvent.newEventId(),
                    source.opportunityNo(),
                    clock.instant(),
                    sourceStatus.name(),
                    OpportunityStatus.INVALID.name(),
                    viewer.staffId(),
                    B2bIdentity.CODE));
        }
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public InquiryReceipt createManual(ManualInquiryCommand c, B2bViewer viewer) {
        Long owner = viewer.lead() ? c.ownerId() : (Long) viewer.staffId();
        if (viewer.lead() && owner != null && staff.roster().owner(owner).isEmpty()) {
            throw new BizException(B2bError.B2B_STAFF_NOT_ASSIGNABLE);
        }
        return inquiryService.submit(
                new SubmitInquiryCommand(
                        c.requestId(),
                        InquirySource.MANUAL,
                        c.type(),
                        c.company(),
                        c.contactName(),
                        c.email(),
                        c.phone(),
                        c.market(),
                        c.quantityNote(),
                        c.message(),
                        c.productNote(),
                        c.listingSlugs(),
                        List.of(),
                        c.language(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null),
                new InquiryService.Manual(viewer.staffId(), owner));
    }

    @Override
    @Transactional
    public ContactReveal reveal(String opportunityNo, Long contactId, B2bViewer viewer) {
        Row o = access.find(opportunityNo, viewer);
        if (o.mergedInto() != null) {
            // 询盘与联系人都在保留的一条上
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        long id = contactId == null ? o.contactId() : contactId;
        List<InquiryRow> rows = repo.inquiries(o.id());
        if (id != o.contactId() && rows.stream().noneMatch(r -> r.contactId() == id)) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        ContactRow c = contacts.find(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (anonymized(c)) {
            throw new BizException(B2bError.B2B_CONTACT_ANONYMIZED);
        }
        Map<String, Map<String, String>> diffs = new LinkedHashMap<>();
        for (InquiryRow r : rows) {
            Map<String, String> d = r.contactId() == id ? diff(r) : Map.of();
            if (!d.isEmpty()) {
                diffs.put(r.inquiryNo(), d);
            }
        }
        return new ContactReveal(
                id,
                secrets.decrypt(c.nameCipher()),
                secrets.decrypt(c.emailCipher()),
                secrets.decrypt(c.phoneCipher()),
                blankToNull(c.companyName()),
                diffs);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireAttachment(String opportunityNo, long attachmentId, B2bViewer viewer) {
        Row o = access.find(opportunityNo, viewer);
        attachments
                .findBound(attachmentId)
                .filter(a -> a.opportunityNo().equals(o.opportunityNo()))
                .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
    }

    // ---------------------------------------------------------------- 辅助

    private Filter filter(OpportunityQuery q, B2bViewer viewer) {
        return new Filter(
                q.statuses().stream().map(Enum::name).toList(),
                q.queue() == null ? null : q.queue().name(),
                q.ownerId(),
                q.unassigned(),
                q.categoryId(),
                B2bFields.line("market", q.market(), B2bFields.MARKET, false),
                q.source() == null ? null : q.source().name(),
                q.type() == null ? null : q.type().name(),
                q.followDue(),
                B2bFields.line("keyword", q.keyword(), B2bFields.COMPANY, false),
                q.includeMerged(),
                viewer.lead(),
                viewer.staffId(),
                now());
    }

    private List<OpportunityRow> rows(List<ViewRow> rows) {
        Map<Long, String> names = rows.isEmpty() ? Map.of() : staff.names();
        Map<Long, List<Bilingual>> titles = repo
                .itemTitles(rows.stream().map(ViewRow::id).toList())
                .stream()
                .collect(Collectors.groupingBy(
                        OpportunityAdminRepository.ItemTitle::opportunityId,
                        Collectors.mapping(t -> B2bJson.read(t.title()), Collectors.toList())));
        LocalDateTime overdue = now().minusHours(settings.firstFollowHours());
        return rows.stream()
                .map(v -> {
                    OpportunityStatus status = OpportunityStatus.valueOf(v.status());
                    return new OpportunityRow(
                            v.opportunityNo(),
                            blankToNull(v.companyName()),
                            PiiMasker.mask(secrets.decrypt(v.nameCipher()), PiiType.NAME),
                            v.market(),
                            status,
                            OpportunityQueue.valueOf(v.queue()),
                            InquiryType.valueOf(v.type()),
                            InquirySource.valueOf(v.source()),
                            ref(v.ownerId(), names),
                            v.categoryId(),
                            titles.getOrDefault(v.id(), List.of()),
                            instant(v.nextFollowAt()),
                            v.mergedInto() == null && followDue(status, v.nextFollowAt()),
                            status == OpportunityStatus.NEW
                                    && v.mergedInto() == null
                                    && v.firstFollowedAt() == null
                                    && !v.createdAt().isAfter(overdue),
                            v.mergedNo(),
                            instant(v.lastActivityAt()),
                            instant(v.createdAt()),
                            v.version());
                })
                .toList();
    }

    private boolean followDue(OpportunityStatus status, LocalDateTime nextFollowAt) {
        return !status.closed() && nextFollowAt != null && !nextFollowAt.isAfter(now());
    }

    private Map<String, String> diff(InquiryRow r) {
        return ContactDiff.read(secrets.decrypt(r.contactDiffCipher()));
    }

    private static Map<String, String> strings(String json) {
        return json == null || json.isBlank() ? Map.of() : B2bJson.JSON.readValue(json, STRINGS);
    }

    static boolean anonymized(ContactRow c) {
        return "ANONYMIZED".equals(c.status());
    }

    private static StaffRef ref(Long id, Map<Long, String> names) {
        return id == null ? null : new StaffRef(id, names.getOrDefault(id, String.valueOf(id)));
    }

    private static OpportunityStatus status(String s) {
        return s == null ? null : OpportunityStatus.valueOf(s);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static String meta(Map<String, String> m) {
        return B2bJson.JSON.writeValueAsString(new TreeMap<>(m));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }
}
