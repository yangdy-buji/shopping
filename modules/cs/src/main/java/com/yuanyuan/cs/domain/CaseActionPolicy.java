package com.yuanyuan.cs.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CsError;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 工单可执行动作（展示与执行共用同一套判定，根约定）：工单详情的 actions 与各写操作的前置校验都调用本类。
 * 坐席动作：ASSIGN（认领 / 分派 / 恢复处理）、TRANSFER、NOTE（内部备注）、REPLY（对请求方可见的回复）、WAIT_REQUESTER、WAIT_INTERNAL、
 * RESOLVE、CLOSE、REOPEN（结案 7 天内）、COMPENSATE（发起赔付）、LINK_ORDER；买家动作：REPLY、WITHDRAW、RATE（结案 7 天内、未评价）。
 */
public final class CaseActionPolicy {

    public static final Duration AFTER_RESOLVE_WINDOW = Duration.ofDays(7);

    private CaseActionPolicy() {}

    public static List<String> opsActions(CaseStatus s, Instant resolvedAt, Instant now) {
        List<String> a = new ArrayList<>();
        boolean open = CaseTransitions.isOpen(s);
        if (CaseTransitions.canMoveTo(s, CaseStatus.ASSIGNED)) {
            a.add("ASSIGN");
        }
        if (open && s != CaseStatus.REOPENED) {
            a.add("TRANSFER");
        }
        if (s != CaseStatus.CLOSED) {
            a.add("NOTE");
        }
        if (open) {
            a.add("REPLY");
        }
        if (CaseTransitions.canMoveTo(s, CaseStatus.WAIT_REQUESTER)) {
            a.add("WAIT_REQUESTER");
        }
        if (CaseTransitions.canMoveTo(s, CaseStatus.WAIT_INTERNAL)) {
            a.add("WAIT_INTERNAL");
        }
        if (CaseTransitions.canMoveTo(s, CaseStatus.RESOLVED)) {
            a.add("RESOLVE");
        }
        if (CaseTransitions.canMoveTo(s, CaseStatus.CLOSED)) {
            a.add("CLOSE");
        }
        if (s == CaseStatus.RESOLVED && withinWindow(resolvedAt, now)) {
            a.add("REOPEN");
        }
        if (open && s != CaseStatus.WAIT_REQUESTER) {
            a.add("COMPENSATE");
        }
        if (open) {
            a.add("LINK_ORDER");
        }
        return a;
    }

    public static List<String> buyerActions(CaseStatus s, Instant resolvedAt, boolean rated, Instant now) {
        List<String> a = new ArrayList<>();
        boolean window = withinWindow(resolvedAt, now);
        if (CaseTransitions.isOpen(s) || (s == CaseStatus.RESOLVED && window)) {
            a.add("REPLY");
        }
        if (CaseTransitions.isOpen(s)) {
            a.add("WITHDRAW");
        }
        if ((s == CaseStatus.RESOLVED || s == CaseStatus.CLOSED) && window && !rated) {
            a.add("RATE");
        }
        return a;
    }

    /** 执行前校验：动作不在可执行列表中时，结案窗口类动作抛 CS_WINDOW_CLOSED，其余 CS_CASE_STATE。 */
    public static void requireOps(String action, CaseStatus s, Instant resolvedAt, Instant now) {
        if (!opsActions(s, resolvedAt, now).contains(action)) {
            throw reject(action, s);
        }
    }

    public static void requireBuyer(String action, CaseStatus s, Instant resolvedAt, boolean rated, Instant now) {
        if (!buyerActions(s, resolvedAt, rated, now).contains(action)) {
            throw reject(action, s);
        }
    }

    private static BizException reject(String action, CaseStatus s) {
        boolean windowed = ("REOPEN".equals(action) || "RATE".equals(action) || "REPLY".equals(action))
                && (s == CaseStatus.RESOLVED || s == CaseStatus.CLOSED);
        return windowed
                ? new BizException(CsError.CS_WINDOW_CLOSED)
                : new BizException(
                        CsError.CS_CASE_STATE,
                        MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", action, s));
    }

    static boolean withinWindow(Instant resolvedAt, Instant now) {
        return resolvedAt != null && !now.isAfter(resolvedAt.plus(AFTER_RESOLVE_WINDOW));
    }
}
