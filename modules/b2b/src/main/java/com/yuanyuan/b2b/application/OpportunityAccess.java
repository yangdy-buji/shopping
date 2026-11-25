package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy.Ownership;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.common.BizException;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 商机的可见范围与动作核对，商机与报价共用这一处。 */
@Component("b2bOpportunityAccess")
class OpportunityAccess {

    private final OpportunityAdminRepository repo;

    OpportunityAccess(OpportunityAdminRepository repo) {
        this.repo = repo;
    }

    /** 不存在或看不到的 B2B_NOT_FOUND。 */
    Row find(String opportunityNo, B2bViewer viewer) {
        return visible(repo.find(no(opportunityNo)).orElse(null), viewer);
    }

    /** 锁住商机行再判（当前读）。 */
    Row lock(String opportunityNo, B2bViewer viewer) {
        return visible(repo.lock(no(opportunityNo)).orElse(null), viewer);
    }

    Set<OpportunityAction> actions(Row o, B2bViewer viewer) {
        return OpportunityActionPolicy.actions(status(o), viewer.lead(), o.mergedInto() != null, ownership(o, viewer));
    }

    void require(Row o, B2bViewer viewer, OpportunityAction action) {
        if (!actions(o, viewer).contains(action)) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
    }

    static OpportunityStatus status(Row o) {
        return OpportunityStatus.valueOf(o.status());
    }

    static void requireVersion(int actual, int expected) {
        if (actual != expected) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    static void changed(int rows) {
        if (rows == 0) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    private static Ownership ownership(Row o, B2bViewer viewer) {
        return OpportunityActionPolicy.ownership(o.ownerId(), viewer.staffId());
    }

    private static Row visible(Row o, B2bViewer viewer) {
        if (o == null || !OpportunityActionPolicy.visible(ownership(o, viewer), viewer.lead())) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        return o;
    }

    private static String no(String opportunityNo) {
        return opportunityNo == null ? "" : opportunityNo;
    }
}
