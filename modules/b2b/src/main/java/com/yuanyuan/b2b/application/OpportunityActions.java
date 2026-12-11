package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.b2b.OpportunityAssigned;
import com.yuanyuan.events.b2b.OpportunityStatusChanged;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** 后台商机的动作：改状态、重开、认领、转交、备注、约跟进。先锁行再判，事务边界在 {@link OpportunityService}。 */
@Component
class OpportunityActions {

    private static final int MAX_FOLLOW_AHEAD_YEARS = 2;

    private final OpportunityAdminRepository repo;
    private final OpportunityRepository opportunities;
    private final OpportunityAccess access;
    private final StaffDirectory staff;
    private final B2bSecrets secrets;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OpportunityActions(
            OpportunityAdminRepository repo,
            OpportunityRepository opportunities,
            OpportunityAccess access,
            StaffDirectory staff,
            B2bSecrets secrets,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.repo = repo;
        this.opportunities = opportunities;
        this.access = access;
        this.staff = staff;
        this.secrets = secrets;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    void changeStatus(String opportunityNo, int version, OpportunityStatus to, String reason, B2bViewer viewer) {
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

    void reopen(String opportunityNo, int version, String reason, B2bViewer viewer) {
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
        String text =
                B2bFields.text("reason", reason, OpportunityService.REASON, OpportunityActionPolicy.reasonRequired(to));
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

    void statusEvent(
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

    void claim(String opportunityNo, int version, B2bViewer viewer) {
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.CLAIM);
        OpportunityAccess.requireVersion(o.version(), version);
        assign(o, viewer.staffId(), viewer.staffId(), "CLAIM", null);
    }

    void transfer(String opportunityNo, int version, long staffId, String note, B2bViewer viewer) {
        Roster roster = staff.roster();
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.TRANSFER);
        String text = B2bFields.text("note", note, OpportunityService.TRANSFER_NOTE, false);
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
                OpportunityFormat.meta(Map.of("by", by)),
                secrets.encrypt(note),
                now);
    }

    void addNote(String opportunityNo, String text, B2bViewer viewer) {
        Row o = access.lock(opportunityNo, viewer);
        access.require(o, viewer, OpportunityAction.NOTE);
        String note = B2bFields.text("text", text, OpportunityService.NOTE, true);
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

    void scheduleFollowUp(String opportunityNo, int version, Instant at, B2bViewer viewer) {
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
                next == null
                        ? null
                        : OpportunityFormat.meta(Map.of(
                                "nextFollowAt", OpportunityFormat.instant(next).toString())),
                null,
                now);
    }

    private LocalDateTime now() {
        return OpportunityFormat.now(clock);
    }
}
