package com.yuanyuan.b2b.api;

import com.yuanyuan.b2b.api.OpportunityAdminApi.StaffRef;
import java.util.List;

/** 商机分派规则（按展示类目指定负责人）与可选的员工（设计 22-B2B 贸易站 §5.3）。 */
public interface AssignRuleApi {

    /** 全部展示类目，没配规则的 staff 为 null。 */
    List<AssignRule> list();

    /** 类目不存在 B2B_NOT_FOUND；员工已停用或没有商机权限 B2B_STAFF_NOT_ASSIGNABLE。在调用方事务里。 */
    void save(long categoryId, long staffId, long operatorId);

    /** 没有规则也成功。 */
    void remove(long categoryId);

    /** 可以当负责人的员工（转交与规则下拉用）。 */
    List<AssignableStaff> assignableStaff();

    /** @param staffActive 规则指定的人现在还能当负责人；false 时新商机落到轮转 */
    record AssignRule(
            long categoryId, Bilingual categoryName, boolean categoryEnabled, StaffRef staff, boolean staffActive) {}

    record AssignableStaff(long staffId, String name, boolean lead) {}
}
