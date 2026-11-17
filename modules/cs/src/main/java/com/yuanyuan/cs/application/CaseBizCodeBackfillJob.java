package com.yuanyuan.cs.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 工单业务身份回填（平台 SPI 计划 A6，变更 platform-spi #53）：worker 启动 1 分钟后跑一次，之后每天一次。
 * 按 id 游标扫 biz_code 为空串且关联了订单的工单，订单号（order_no，没有时 parent_order_no）每批 ≤ 500 个交给交易
 * {@link OrderBizCodeQueryApi}；查不到的不写。只写空串行（条件更新），不动 version 与 updated_at，重跑不改已有值。
 * 不用 sys_config 完成标记：扫描只命中“关联了订单且仍为空串”的行，开销与这些行数成正比。
 */
@Component
@Profile("worker")
class CaseBizCodeBackfillJob {

    static final String NAME = "cs.biz-code-backfill";

    private static final Logger log = LoggerFactory.getLogger(CaseBizCodeBackfillJob.class);

    private final CaseMapper cases;
    private final OrderBizCodeQueryApi bizCodes;
    private final JobHeartbeat heartbeat;

    CaseBizCodeBackfillJob(CaseMapper cases, OrderBizCodeQueryApi bizCodes, JobHeartbeat heartbeat) {
        this.cases = cases;
        this.bizCodes = bizCodes;
        this.heartbeat = heartbeat;
    }

    @Scheduled(
            initialDelayString = "${shop.biz-code-backfill.initial-delay:PT1M}",
            fixedDelayString = "${shop.biz-code-backfill.interval:PT24H}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        backfill();
        heartbeat.success(NAME);
    }

    /** @return 本次写入的工单数 */
    int backfill() {
        // 每行最多两个号（子单、父单），一批 250 行保证一次查询不超过交易接口的 500 上限
        int batchSize = OrderBizCodeQueryApi.MAX_BATCH / 2;
        long after = 0;
        int filled = 0;
        List<CaseRow> batch;
        do {
            batch = cases.emptyBizCodeAfter(after, batchSize);
            if (batch.isEmpty()) {
                break;
            }
            List<String> nos = new ArrayList<>();
            for (CaseRow r : batch) {
                nos.add(r.orderNo);
                nos.add(r.parentOrderNo);
            }
            Map<String, String> found = bizCodes.bizCodesByOrderNos(nos);
            for (CaseRow r : batch) {
                String code = pick(found, r.orderNo, r.parentOrderNo);
                if (!code.isEmpty()) {
                    filled += cases.fillBizCode(r.id, code);
                }
            }
            after = batch.getLast().id;
        } while (batch.size() == batchSize);
        if (filled > 0) {
            log.info("cs_case biz_code backfilled for {} cases", filled);
        }
        return filled;
    }

    /** 子单号优先，其次父单号（与建单时 {@link CaseService#bizCodeOf} 同一顺序）。 */
    static String pick(Map<String, String> found, String orderNo, String parentOrderNo) {
        for (String no : new String[] {orderNo, parentOrderNo}) {
            String code = no == null || no.isBlank() ? null : found.get(no);
            if (code != null && !code.isBlank()) {
                return code;
            }
        }
        return "";
    }
}
