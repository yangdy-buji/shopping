package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.infrastructure.AssignRepository;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 商机默认负责人（设计 22-B2B 贸易站 §5.3）：首个商品的类目规则 → 轮转业务员 → 没有业务员则轮转主管 → 没有则空（未分派，有商机权限的都能看到）。
 * 规则指定的人已停用或没有商机权限时落到轮转。轮转在一行锁上串行，所以并发的两个询盘不会派给同一人（人数 ≥ 2 时）。
 */
@Component
class OpportunityAssigner {

    private final AssignRepository repo;

    OpportunityAssigner(AssignRepository repo) {
        this.repo = repo;
    }

    enum By {
        RULE,
        ROTATION,
        LEAD,
        /** 后台手工建时指定。 */
        MANUAL
    }

    record Assignment(long staffId, By by) {}

    /** 没有人可派返回 null。必须在建商机的事务里、尽量靠后调用（锁到事务结束）。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Assignment assign(Long categoryId, Roster roster, LocalDateTime now) {
        if (categoryId != null) {
            Long rule = repo.ruleStaff(categoryId).orElse(null);
            if (rule != null && roster.owner(rule).isPresent()) {
                return new Assignment(rule, By.RULE);
            }
        }
        List<Long> salesmen = roster.salesmen();
        if (!salesmen.isEmpty()) {
            return new Assignment(next(salesmen, now), By.ROTATION);
        }
        List<Long> leads = roster.leads().stream().map(StaffDirectory.Staff::id).toList();
        return leads.isEmpty() ? null : new Assignment(next(leads, now), By.LEAD);
    }

    private long next(List<Long> staffIds, LocalDateTime now) {
        repo.lockRotation();
        Map<Long, LocalDateTime> last = repo.lastAssigned(staffIds);
        long chosen = staffIds.getFirst();
        LocalDateTime latest = null;
        for (long id : staffIds) {
            LocalDateTime at = last.get(id);
            LocalDateTime chosenAt = last.get(chosen);
            // 没轮到过的最先；同样早的按 id
            if (chosenAt != null && (at == null || at.isBefore(chosenAt))) {
                chosen = id;
            }
            if (at != null && (latest == null || at.isAfter(latest))) {
                latest = at;
            }
        }
        // 严格递增：列只到毫秒，先截断再比，否则不到 1 毫秒的差距落库后并列，下一单会又派给同一人
        LocalDateTime ms = now.truncatedTo(ChronoUnit.MILLIS);
        LocalDateTime at = latest != null && !ms.isAfter(latest) ? latest.plus(1, ChronoUnit.MILLIS) : ms;
        repo.assigned(chosen, at);
        return chosen;
    }
}
