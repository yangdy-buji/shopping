package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.application.StaffDirectory.Staff;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.b2b.OpportunityAssigned;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 转交通知：发给新负责人。补投时已又转给别人的、新负责人已停用的不发。 */
@Component("b2bAssignedMailListener")
@NoLockRetry
class AssignedMailListener {

    private final OpportunityAdminRepository opportunities;
    private final StaffDirectory staff;
    private final B2bMails mails;

    AssignedMailListener(OpportunityAdminRepository opportunities, StaffDirectory staff, B2bMails mails) {
        this.opportunities = opportunities;
        this.staff = staff;
        this.mails = mails;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OpportunityAssigned e) {
        Row o = opportunities.find(e.bizNo()).orElse(null);
        if (o == null || o.ownerId() == null || o.ownerId() != e.ownerId()) {
            return;
        }
        Staff to = staff.roster().owner(e.ownerId()).orElse(null);
        if (to == null || to.email() == null || to.email().isBlank()) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("opportunityNo", o.opportunityNo());
        v.put("status", statusText(OpportunityStatus.valueOf(o.status())));
        v.put("opportunityUrl", mails.opportunityUrl(o.opportunityNo()));
        mails.assigned(to.id(), to.email(), e.eventId(), v);
    }

    private static String statusText(OpportunityStatus s) {
        return switch (s) {
            case NEW -> "新商机";
            case FOLLOWING -> "跟进中";
            case QUOTED -> "已报价";
            case SAMPLING -> "样品";
            case NEGOTIATING -> "谈判";
            case WON -> "成交";
            case LOST -> "丢单";
            case INVALID -> "无效";
        };
    }
}
