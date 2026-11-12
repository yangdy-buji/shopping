package com.yuanyuan.report.api;

import java.time.LocalDate;
import java.util.List;

/**
 * 钱货互锁巡检差异的复核（UAT E17，变更 iteration-5 #721）：规则修订后，把某组合的存量 OPEN 差异按现行规则重新判定一遍，不再命中的条件更新为 RESOLVED
 * （WHERE status = 'OPEN'，0 行表示已被并发处置），仍命中或取不到事实的保持 OPEN，不删除数据。只允许规则修订过、判定不依赖执行时刻的组合
 * （一期为组合 4），其余抛 REPORT_RECHECK_UNSUPPORTED；理由必填（≤ 255）。
 * 调用方：web-admin（payment:reconcile），在同一事务内按 {@link RecheckResult#resolvedDiffs()} 逐条记审计 report:consistency:recheck。
 */
public interface ConsistencyReviewApi {

    RecheckResult recheck(RecheckCommand cmd);

    /**
     * @param checkNo 禁止组合编号
     * @param reason 必填，≤ 255（审计由调用方记录，这里只校验）
     */
    record RecheckCommand(int checkNo, String reason) {}

    /** 本次关闭的一条差异。 */
    record ResolvedDiff(long id, int checkNo, String orderNo, LocalDate businessDay) {}

    /**
     * @param checked 本次读到的 OPEN 差异数（单次最多 1000 条，多于此数可再次执行）
     * @param resolvedDiffs 按现行规则不再命中、已置 RESOLVED 的差异
     * @param stillOpen 仍命中、保持 OPEN 的条数
     * @param skipped 取不到子单事实（不存在或未付款）或取数失败、保持 OPEN 的条数
     */
    record RecheckResult(int checkNo, int checked, List<ResolvedDiff> resolvedDiffs, int stillOpen, int skipped) {}
}
