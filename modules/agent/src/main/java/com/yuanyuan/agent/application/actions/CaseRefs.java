package com.yuanyuan.agent.application.actions;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.OpsCaseApi;
import java.util.Optional;

/** 客服类动作共用：按工单号取工单（查不到为空）、是否已结、关联订单号。 */
final class CaseRefs {

    private CaseRefs() {}

    static Optional<CaseDetailView> find(OpsCaseApi cases, String caseNo) {
        if (caseNo == null || caseNo.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(cases.detail(caseNo.strip()));
        } catch (BizException e) {
            return Optional.empty();
        }
    }

    /** 已解决或已关闭：不再由 AI 回复或分类（重开后才可以）。 */
    static boolean closed(CaseDetailView c) {
        CaseStatus s = c.summary() == null ? null : c.summary().status();
        return s == CaseStatus.RESOLVED || s == CaseStatus.CLOSED;
    }

    static String orderNo(CaseDetailView c) {
        return c.summary() == null || c.summary().orderNo() == null
                ? ""
                : c.summary().orderNo();
    }
}
