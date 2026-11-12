package com.yuanyuan.report.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.report.api.ConsistencyReviewApi;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.ConsistencyRules;
import com.yuanyuan.report.infrastructure.ReportMapper;
import com.yuanyuan.report.infrastructure.ReportMapper.OpenDiffRow;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 存量巡检差异按现行规则复核（UAT E17，变更 iteration-5 #721）。取数与巡检同一入口 {@link CrossModuleQueries#consistencyFacts}，
 * 判定同一 {@link ConsistencyRules#check}；不再命中 → 条件更新 RESOLVED，否则保持 OPEN。不删除数据。审计由调用方（web-admin）按返回的
 * resolvedDiffs 在同一事务内逐条记录（与其他后台写操作同一做法）。
 */
@Service
class ConsistencyRecheckService implements ConsistencyReviewApi {

    private static final Logger log = LoggerFactory.getLogger(ConsistencyRecheckService.class);

    /**
     * 可复核的组合。11（发货超期）、14（到期未退）、16（失败超 1 小时）依赖执行时刻，重算会把当时真实发生的违规静默关掉；其余组合的事实会随后续处理变化
     * （如补退款后不再命中），也不宜由规则复核自动关闭。一期只放开规则修订过的组合 4（变更 iteration-5 #720），按需逐个放开并登记设计变更。
     */
    static final Set<Integer> RECHECKABLE = Set.of(4);

    /** 单次复核上限；更多的再次执行。 */
    static final long BATCH = 1000;

    private final CrossModuleQueries queries;
    private final ReportMapper mapper;
    private final SysConfig config;
    private final Clock clock;

    ConsistencyRecheckService(CrossModuleQueries queries, ReportMapper mapper, SysConfig config, Clock clock) {
        this.queries = queries;
        this.mapper = mapper;
        this.config = config;
        this.clock = clock;
    }

    @Override
    @Transactional
    public RecheckResult recheck(RecheckCommand cmd) {
        if (!RECHECKABLE.contains(cmd.checkNo())) {
            throw new BizException(ReportError.REPORT_RECHECK_UNSUPPORTED);
        }
        String reason = cmd.reason() == null ? "" : cmd.reason().strip();
        if (reason.isEmpty() || reason.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "report.reasonRequired"));
        }
        Instant now = clock.instant();
        ConsistencyRules.Durations d = ConsistencyCheckService.durations(config);
        List<OpenDiffRow> rows = mapper.openConsistency(cmd.checkNo(), BATCH);
        List<ResolvedDiff> resolved = new ArrayList<>();
        int stillOpen = 0;
        int skipped = 0;
        for (OpenDiffRow r : rows) {
            Optional<ConsistencyRules.Facts> facts;
            try {
                facts = queries.consistencyFacts(r.orderNo);
            } catch (RuntimeException e) {
                log.warn("consistency recheck skipped a diff: id={} order={}", r.id, r.orderNo, e);
                skipped++;
                continue;
            }
            if (facts.isEmpty()) {
                skipped++;
                continue;
            }
            if (ConsistencyRules.check(facts.get(), d, now).contains(r.checkNo)) {
                stillOpen++;
                continue;
            }
            if (mapper.resolveConsistency(r.id, BusinessDay.utc(now)) != 1) {
                continue; // 已被并发处置
            }
            resolved.add(new ResolvedDiff(r.id, r.checkNo, r.orderNo, r.businessDay));
        }
        log.info(
                "consistency recheck #{}: {} checked, {} resolved, {} still open, {} skipped",
                cmd.checkNo(),
                rows.size(),
                resolved.size(),
                stillOpen,
                skipped);
        return new RecheckResult(cmd.checkNo(), rows.size(), resolved, stillOpen, skipped);
    }
}
