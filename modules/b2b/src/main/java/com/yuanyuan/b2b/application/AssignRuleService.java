package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.AssignRuleApi;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.OpportunityAdminApi.StaffRef;
import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.infrastructure.AssignRepository;
import com.yuanyuan.b2b.infrastructure.CategoryRepository;
import com.yuanyuan.common.BizException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 商机分派规则：按展示类目指定负责人（读取在 {@link OpportunityAssigner}）。 */
@Service("b2bAssignRuleService")
class AssignRuleService implements AssignRuleApi {

    private final AssignRepository repo;
    private final CategoryRepository categories;
    private final StaffDirectory staff;
    private final Clock clock;

    AssignRuleService(AssignRepository repo, CategoryRepository categories, StaffDirectory staff, Clock clock) {
        this.repo = repo;
        this.categories = categories;
        this.staff = staff;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AssignRule> list() {
        Map<Long, Long> rules = repo.rules();
        Map<Long, String> names = staff.names();
        Roster roster = staff.roster();
        return categories.list().stream()
                .map(c -> {
                    Long id = rules.get(c.id());
                    return new AssignRule(
                            c.id(),
                            B2bJson.read(c.name()),
                            c.enabled(),
                            id == null ? null : new StaffRef(id, names.getOrDefault(id, String.valueOf(id))),
                            id != null && roster.owner(id).isPresent());
                })
                .toList();
    }

    @Override
    @Transactional
    public void save(long categoryId, long staffId, long operatorId) {
        if (categories.find(categoryId).isEmpty()) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        if (staff.roster().owner(staffId).isEmpty()) {
            throw new BizException(B2bError.B2B_STAFF_NOT_ASSIGNABLE);
        }
        repo.saveRule(categoryId, staffId, operatorId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    @Override
    @Transactional
    public void remove(long categoryId) {
        repo.removeRule(categoryId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AssignableStaff> assignableStaff() {
        Map<Long, String> names = staff.names();
        return staff.roster().staff().stream()
                .filter(StaffDirectory.Staff::canOwn)
                .map(s -> new AssignableStaff(s.id(), names.getOrDefault(s.id(), String.valueOf(s.id())), s.lead()))
                .toList();
    }
}
