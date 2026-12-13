package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.QuoteRepository;
import com.yuanyuan.b2b.infrastructure.QuoteRepository.VersionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.b2b.OpportunityStatusChanged;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

/** 后台商机合并：按“联系人 → 原商机 → 保留商机 → 报价”加锁，迁移询盘、事件与报价草稿。事务边界在 {@link OpportunityService}。 */
@Component
class OpportunityMerger {

    private final OpportunityAdminRepository repo;
    private final OpportunityRepository opportunities;
    private final OpportunityAccess access;
    private final ContactRepository contacts;
    private final QuoteRepository quotes;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final OpportunityActions actions;

    OpportunityMerger(
            OpportunityAdminRepository repo,
            OpportunityRepository opportunities,
            OpportunityAccess access,
            ContactRepository contacts,
            QuoteRepository quotes,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock,
            OpportunityActions actions) {
        this.repo = repo;
        this.opportunities = opportunities;
        this.access = access;
        this.contacts = contacts;
        this.quotes = quotes;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
        this.actions = actions;
    }

    void merge(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer) {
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

    /**
     * 把原商机合并进保留商机：先锁联系人再锁两条商机；保留商机须有 MERGE 权限且版本一致，原商机不可被合并抛 B2B_ACTION_NOT_ALLOWED，锁到前又并进了别人的询盘抛 B2B_CONFLICT。
     * 双方都有报价草稿抛 B2B_QUOTE_DRAFT_EXISTS；原商机的草稿按版本号续接移到保留商机，时间线、询盘、已并入的商机都改指保留商机，原商机标记已合并。
     * 保留商机吸收原商机的负责人、类目等空字段；原在 SALES、保留在 OTHER 的升为 SALES；任一方发过报价的，状态按报价已发推进。
     * 双方写 MERGED 时间线（原商机记为 INVALID），原商机原来不是 INVALID 的发 OpportunityStatusChanged 事件。
     */
    private void doMerge(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer) {
        Locked locked = lockPair(keepNo, keepVersion, sourceNo, viewer);
        Row source = locked.source();
        Row keep = locked.keep();
        OpportunityStatus sourceStatus = locked.sourceStatus();
        LocalDateTime now = now();
        Quotes versions = moveDrafts(source, keep, now);
        repo.moveEvents(source.id(), keep.id());
        repo.moveInquiries(source.id(), keep.id(), now);
        repo.repointMerged(source.id(), keep.id(), now);
        OpportunityAccess.changed(repo.markMerged(source.id(), source.version(), keep.id(), now));
        Absorbed a = absorb(source, keep, versions, now);
        keepEvents(source, keep, a, viewer, now);
        mergedEvents(source, keep, sourceStatus, viewer, now);
    }

    /** 加锁后的两条商机与原商机合并前的状态。 */
    private record Locked(Row source, Row keep, OpportunityStatus sourceStatus) {}

    /** 双方的报价版本（已加锁）。 */
    private record Quotes(List<VersionRow> source, List<VersionRow> keep) {}

    /** 保留商机吸收后的结果：是否升 SALES、原状态、合并后的状态。 */
    private record Absorbed(boolean toSales, OpportunityStatus keepStatus, OpportunityStatus merged) {}

    /** 按“联系人 → 原商机 → 保留商机”加锁并校验权限、可合并、版本，以及锁到前没有并进别人的询盘。 */
    private Locked lockPair(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer) {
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
        return new Locked(source, keep, sourceStatus);
    }

    /** 锁双方报价；双方都有草稿抛 B2B_QUOTE_DRAFT_EXISTS，原商机的草稿按版本号续接移到保留商机。 */
    private Quotes moveDrafts(Row source, Row keep, LocalDateTime now) {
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
        return new Quotes(sourceQuotes, keepQuotes);
    }

    /** 保留商机吸收原商机的空字段；原在 SALES、保留在 OTHER 的升 SALES；任一方发过报价的按报价已发推进状态。 */
    private Absorbed absorb(Row source, Row keep, Quotes versions, LocalDateTime now) {
        List<VersionRow> sourceQuotes = versions.source();
        List<VersionRow> keepQuotes = versions.keep();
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
        return new Absorbed(toSales, keepStatus, merged);
    }

    /** 保留商机因合并而变的时间线：升队列、接手负责人、状态推进。 */
    private void keepEvents(Row source, Row keep, Absorbed a, B2bViewer viewer, LocalDateTime now) {
        if (a.toSales()) {
            opportunities.insertEvent(
                    ids.nextId(),
                    keep.id(),
                    "QUEUE",
                    "STAFF",
                    viewer.staffId(),
                    null,
                    null,
                    null,
                    OpportunityFormat.meta(Map.of("from", keep.queue(), "to", source.queue(), "by", "MERGE")),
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
                    OpportunityFormat.meta(Map.of("by", "MERGE")),
                    null,
                    now);
        }
        if (a.merged() != a.keepStatus()) {
            actions.statusEvent(keep, a.keepStatus(), a.merged(), viewer.staffId(), null, now);
        }
    }

    /** 双方写 MERGED 时间线（原商机记为 INVALID），原商机原来不是 INVALID 的发 OpportunityStatusChanged。 */
    private void mergedEvents(
            Row source, Row keep, OpportunityStatus sourceStatus, B2bViewer viewer, LocalDateTime now) {
        opportunities.insertEvent(
                ids.nextId(),
                keep.id(),
                "MERGED",
                "STAFF",
                viewer.staffId(),
                source.id(),
                null,
                null,
                OpportunityFormat.meta(Map.of("from", source.opportunityNo())),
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
                OpportunityFormat.meta(Map.of("into", keep.opportunityNo())),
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

    private LocalDateTime now() {
        return OpportunityFormat.now(clock);
    }
}
