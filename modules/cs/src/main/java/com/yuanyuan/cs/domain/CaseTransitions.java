package com.yuanyuan.cs.domain;

import static com.yuanyuan.cs.api.CaseStatus.ASSIGNED;
import static com.yuanyuan.cs.api.CaseStatus.CLOSED;
import static com.yuanyuan.cs.api.CaseStatus.NEW;
import static com.yuanyuan.cs.api.CaseStatus.REOPENED;
import static com.yuanyuan.cs.api.CaseStatus.RESOLVED;
import static com.yuanyuan.cs.api.CaseStatus.WAIT_INTERNAL;
import static com.yuanyuan.cs.api.CaseStatus.WAIT_REQUESTER;
import static com.yuanyuan.cs.api.CaseStatus.WAIT_SELLER;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CsError;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工单状态迁移（设计 §2 CaseStatus.NEXT；枚举在 cs.api，迁移表放在领域层）。不放宽设计的迁移表：
 * 买家撤回、请求方回复等组合动作由 {@link #pathTo} 按合法迁移逐步走到目标（变更 #129）。
 */
public final class CaseTransitions {

    private static final Map<CaseStatus, Set<CaseStatus>> NEXT = Map.ofEntries(
            Map.entry(NEW, EnumSet.of(ASSIGNED, RESOLVED, CLOSED)),
            Map.entry(ASSIGNED, EnumSet.of(ASSIGNED, WAIT_REQUESTER, WAIT_SELLER, WAIT_INTERNAL, RESOLVED)),
            Map.entry(WAIT_REQUESTER, EnumSet.of(ASSIGNED, CLOSED)),
            Map.entry(WAIT_SELLER, EnumSet.of(ASSIGNED, RESOLVED)),
            Map.entry(WAIT_INTERNAL, EnumSet.of(ASSIGNED, RESOLVED)),
            Map.entry(RESOLVED, EnumSet.of(CLOSED, REOPENED)),
            Map.entry(REOPENED, EnumSet.of(ASSIGNED)),
            Map.entry(CLOSED, EnumSet.noneOf(CaseStatus.class)));

    private CaseTransitions() {}

    public static boolean canMoveTo(CaseStatus from, CaseStatus to) {
        return NEXT.get(from).contains(to);
    }

    public static void require(CaseStatus from, CaseStatus to) {
        if (!canMoveTo(from, to)) {
            throw new BizException(
                    CsError.CS_CASE_STATE, MessageText.variant(CsError.CS_CASE_STATE, "transition", from, to));
        }
    }

    /** WAIT_REQUESTER 期间暂停解决时限计时。 */
    public static boolean pausesSla(CaseStatus s) {
        return s == WAIT_REQUESTER;
    }

    public static boolean isOpen(CaseStatus s) {
        return s != RESOLVED && s != CLOSED;
    }

    /**
     * 从 from 走到 to 的最短合法路径（不含 from，含 to）；不可达返回空列表。用于撤回（→ CLOSED）等需要经过中间状态的组合动作。
     */
    public static List<CaseStatus> pathTo(CaseStatus from, CaseStatus to) {
        if (from == to) {
            return List.of();
        }
        Map<CaseStatus, CaseStatus> prev = new java.util.EnumMap<>(CaseStatus.class);
        java.util.ArrayDeque<CaseStatus> queue = new java.util.ArrayDeque<>();
        queue.add(from);
        prev.put(from, from);
        while (!queue.isEmpty()) {
            CaseStatus cur = queue.poll();
            for (CaseStatus n : NEXT.get(cur)) {
                if (prev.containsKey(n)) {
                    continue;
                }
                prev.put(n, cur);
                if (n == to) {
                    List<CaseStatus> path = new ArrayList<>();
                    for (CaseStatus s = to; s != from; s = prev.get(s)) {
                        path.addFirst(s);
                    }
                    return path;
                }
                queue.add(n);
            }
        }
        return List.of();
    }
}
