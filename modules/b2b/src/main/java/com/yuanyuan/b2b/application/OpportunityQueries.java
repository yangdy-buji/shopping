package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.InquiryApi.InquiryAttachment;
import com.yuanyuan.b2b.api.InquiryApi.InquiryItem;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityAdminApi.ContactCard;
import com.yuanyuan.b2b.api.OpportunityAdminApi.Duplicate;
import com.yuanyuan.b2b.api.OpportunityAdminApi.ExportRow;
import com.yuanyuan.b2b.api.OpportunityAdminApi.InquiryCard;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityDetail;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityQuery;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityRow;
import com.yuanyuan.b2b.api.OpportunityAdminApi.TimelineItem;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.ItemRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.EventRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Filter;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.InquiryRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.ViewRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.pii.PiiType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 后台商机的查询：列表、导出、待办计数与详情。只读，事务边界在 {@link OpportunityService}。 */
@Component
class OpportunityQueries {

    private static final int MAX_DUPLICATES = 20;
    private static final int EXPORT_BATCH = 500;

    private final OpportunityAdminRepository repo;
    private final OpportunityAccess access;
    private final InquiryRepository inquiries;
    private final ContactRepository contacts;
    private final ContactAccess contactAccess;
    private final AttachmentRepository attachments;
    private final QuoteService quoteService;
    private final StaffDirectory staff;
    private final B2bSecrets secrets;
    private final B2bSettings settings;
    private final Clock clock;

    OpportunityQueries(
            OpportunityAdminRepository repo,
            OpportunityAccess access,
            InquiryRepository inquiries,
            ContactRepository contacts,
            ContactAccess contactAccess,
            AttachmentRepository attachments,
            QuoteService quoteService,
            StaffDirectory staff,
            B2bSecrets secrets,
            B2bSettings settings,
            Clock clock) {
        this.repo = repo;
        this.access = access;
        this.inquiries = inquiries;
        this.contacts = contacts;
        this.contactAccess = contactAccess;
        this.attachments = attachments;
        this.quoteService = quoteService;
        this.staff = staff;
        this.secrets = secrets;
        this.settings = settings;
        this.clock = clock;
    }

    PageResult<OpportunityRow> search(OpportunityQuery query, B2bViewer viewer, PageQuery page) {
        Filter f = filter(query, viewer);
        return PageResult.of(rows(repo.search(f, page.size(), page.offset())), repo.count(f), page);
    }

    List<ExportRow> export(OpportunityQuery query, B2bViewer viewer, int limit, boolean plainContact) {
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

    Map<String, Long> todoCounts(B2bViewer viewer) {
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

    OpportunityDetail get(String opportunityNo, B2bViewer viewer) {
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
                OpportunityFormat.blankToNull(v.companyName()),
                o.market(),
                o.categoryId(),
                OpportunityFormat.ref(o.ownerId(), names),
                OpportunityFormat.instant(o.nextFollowAt()),
                followDue(status, o.nextFollowAt()),
                OpportunityFormat.instant(o.firstFollowedAt()),
                o.closeReason(),
                OpportunityFormat.instant(o.closedAt()),
                o.chatSessionId(),
                v.mergedNo(),
                repo.mergedFrom(o.id()),
                OpportunityFormat.instant(o.lastActivityAt()),
                OpportunityFormat.instant(o.createdAt()),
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
                                        OpportunityFormat.blankToNull(d.companyName()),
                                        OpportunityStatus.valueOf(d.status()),
                                        d.contactId() == o.contactId(),
                                        OpportunityFormat.instant(d.createdAt())))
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
                            OpportunityService.anonymized(c),
                            !OpportunityService.anonymized(c) && contactAccess.contactEditable(id, viewer),
                            PiiMasker.mask(secrets.decrypt(c.nameCipher()), PiiType.NAME),
                            PiiMasker.mask(secrets.decrypt(c.emailCipher()), PiiType.EMAIL),
                            PiiMasker.mask(secrets.decrypt(c.phoneCipher()), PiiType.PHONE),
                            OpportunityFormat.blankToNull(c.companyName()),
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
                        OpportunityFormat.strings(r.utm()),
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
                        OpportunityFormat.instant(r.createdAt())))
                .toList();
    }

    private List<TimelineItem> timeline(long opportunityId, Map<Long, String> names) {
        List<TimelineItem> out = new ArrayList<>();
        for (EventRow e : repo.events(opportunityId)) {
            out.add(new TimelineItem(
                    e.id(),
                    e.type(),
                    e.actorType(),
                    "STAFF".equals(e.actorType()) ? OpportunityFormat.ref(e.actorId(), names) : null,
                    "ASSIGNED".equals(e.type()) ? OpportunityFormat.ref(e.refId(), names) : null,
                    "ASSIGNED".equals(e.type()) ? null : e.refId(),
                    OpportunityFormat.status(e.fromStatus()),
                    OpportunityFormat.status(e.toStatus()),
                    OpportunityFormat.strings(e.meta()),
                    secrets.decrypt(e.noteCipher()),
                    e.originNo(),
                    OpportunityFormat.instant(e.createdAt())));
        }
        return out;
    }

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
                            OpportunityFormat.blankToNull(v.companyName()),
                            PiiMasker.mask(secrets.decrypt(v.nameCipher()), PiiType.NAME),
                            v.market(),
                            status,
                            OpportunityQueue.valueOf(v.queue()),
                            InquiryType.valueOf(v.type()),
                            InquirySource.valueOf(v.source()),
                            OpportunityFormat.ref(v.ownerId(), names),
                            v.categoryId(),
                            titles.getOrDefault(v.id(), List.of()),
                            OpportunityFormat.instant(v.nextFollowAt()),
                            v.mergedInto() == null && followDue(status, v.nextFollowAt()),
                            status == OpportunityStatus.NEW
                                    && v.mergedInto() == null
                                    && v.firstFollowedAt() == null
                                    && !v.createdAt().isAfter(overdue),
                            v.mergedNo(),
                            OpportunityFormat.instant(v.lastActivityAt()),
                            OpportunityFormat.instant(v.createdAt()),
                            v.version());
                })
                .toList();
    }

    private boolean followDue(OpportunityStatus status, LocalDateTime nextFollowAt) {
        return !status.closed() && nextFollowAt != null && !nextFollowAt.isAfter(now());
    }

    Map<String, String> diff(InquiryRow r) {
        return ContactDiff.read(secrets.decrypt(r.contactDiffCipher()));
    }

    private LocalDateTime now() {
        return OpportunityFormat.now(clock);
    }
}
