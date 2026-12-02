package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.application.StaffDirectory.Staff;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.DueRow;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.common.site.SiteContext;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 跟进提醒邮件：下次跟进到期发负责人（没有或已停用发全部主管）；新商机过了首次跟进时限发全部主管。每条每次到期只提醒一次：
 * 先发（按“商机 + 这次到期”幂等，临时故障由发送记录重投）再记已提醒，中间退出重跑也不会发第二封。没人可发的不记，等有人了再提醒。
 */
@Component("b2bFollowReminder")
class FollowReminder {

    private static final Logger log = LoggerFactory.getLogger(FollowReminder.class);
    private static final int BATCH = 200;
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z", Locale.US);

    private final OpportunityAdminRepository repo;
    private final StaffDirectory staff;
    private final B2bMails mails;
    private final B2bSettings settings;
    private final ShopMessages messages;
    private final Clock clock;

    FollowReminder(
            OpportunityAdminRepository repo,
            StaffDirectory staff,
            B2bMails mails,
            B2bSettings settings,
            ShopMessages messages,
            Clock clock) {
        this.repo = repo;
        this.staff = staff;
        this.mails = mails;
        this.settings = settings;
        this.messages = messages;
        this.clock = clock;
    }

    private interface Source {
        List<DueRow> after(long id);
    }

    void remind() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Roster roster = staff.roster();
        each(id -> repo.followDue(now, id, BATCH), o -> followDue(o, roster));
        LocalDateTime before = now.minusHours(settings.firstFollowHours());
        each(id -> repo.firstFollowOverdue(before, id, BATCH), o -> firstFollow(o, roster, now));
    }

    private void each(Source source, ToIntFunction<DueRow> work) {
        long after = 0;
        while (true) {
            List<DueRow> batch = source.after(after);
            for (DueRow o : batch) {
                after = o.id();
                JobRound.item();
                try {
                    work.applyAsInt(o);
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn(
                            "b2b follow reminder failed: opportunity={}, cause={}",
                            o.opportunityNo(),
                            e.getClass().getSimpleName());
                }
            }
            if (batch.size() < BATCH) {
                return;
            }
        }
    }

    private int followDue(DueRow o, Roster roster) {
        List<Staff> to = o.ownerId() == null
                ? roster.leads()
                : roster.owner(o.ownerId()).map(List::of).orElseGet(roster::leads);
        String request = "b2b-follow:" + o.id() + ":"
                + o.nextFollowAt().toInstant(ZoneOffset.UTC).toEpochMilli();
        return send(o, to, request, "followDue", o.nextFollowAt())
                ? repo.markFollowReminded(o.id(), o.nextFollowAt())
                : 0;
    }

    private int firstFollow(DueRow o, Roster roster, LocalDateTime now) {
        return send(
                        o,
                        roster.leads(),
                        "b2b-first-follow:" + o.id(),
                        "firstFollow",
                        o.createdAt().plusHours(settings.firstFollowHours()))
                ? repo.markFirstFollowReminded(o.id(), now)
                : 0;
    }

    private boolean send(DueRow o, List<Staff> to, String request, String reason, LocalDateTime dueAt) {
        List<Staff> reachable = to.stream()
                .filter(s -> s.email() != null && !s.email().isBlank())
                .toList();
        if (reachable.isEmpty()) {
            log.warn("b2b opportunity {} has nobody to remind", o.opportunityNo());
            return false;
        }
        String key = "B2B_REMIND." + reason;
        Map<String, String> v = new LinkedHashMap<>();
        v.put("opportunityNo", o.opportunityNo());
        v.put("reason", messages.text(key, List.of(), key, Locale.SIMPLIFIED_CHINESE));
        v.put("dueAt", TIME.format(dueAt.atZone(ZoneOffset.UTC).withZoneSameInstant(BUSINESS_ZONE)));
        v.put("opportunityUrl", mails.opportunityUrl(o.opportunityNo()));
        RuntimeException failed = null;
        for (Staff s : reachable) {
            try {
                mails.followDue(s.id(), s.email(), request, v);
            } catch (RuntimeException e) {
                failed = e;
            }
        }
        if (failed != null) {
            throw failed;
        }
        return true;
    }
}
