package com.yuanyuan.settlement.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.settlement.infrastructure.LedgerMapper;
import com.yuanyuan.settlement.infrastructure.LedgerMapper.JournalRow;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import java.util.List;
import java.util.Map;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 凭证业务身份回填（平台 SPI 计划 A6，变更 platform-spi #48）：worker 启动 1 分钟后跑一次，之后每天一次。
 * 按 id 游标扫 biz_code 为空串的凭证，把业务号（biz_no）每批 ≤ 500 个交给交易 {@link OrderBizCodeQueryApi}：
 * 业务号是子单号得子单身份、父单号得公共祖先；不是订单号（包裹、售后、退款、赔付、库存调整等）查不到即不写。
 * 只写空串行（条件更新），重跑不改已有值；不动金额与分录。不用 sys_config 完成标记：扫描只命中空串行，开销与空串行数成正比。
 */
@Component
@Profile("worker")
class LedgerBizCodeBackfillJob {

    static final String NAME = "settlement.biz-code-backfill";

    private static final Logger log = LoggerFactory.getLogger(LedgerBizCodeBackfillJob.class);

    private final LedgerMapper ledger;
    private final OrderBizCodeQueryApi bizCodes;
    private final JobHeartbeat heartbeat;

    LedgerBizCodeBackfillJob(LedgerMapper ledger, OrderBizCodeQueryApi bizCodes, JobHeartbeat heartbeat) {
        this.ledger = ledger;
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

    /** @return 本次写入的凭证数 */
    int backfill() {
        int batchSize = OrderBizCodeQueryApi.MAX_BATCH;
        long after = 0;
        int filled = 0;
        List<JournalRow> batch;
        do {
            batch = ledger.emptyBizCodeAfter(after, batchSize);
            if (batch.isEmpty()) {
                break;
            }
            Map<String, String> found =
                    bizCodes.bizCodesByOrderNos(batch.stream().map(r -> r.bizNo).toList());
            for (JournalRow r : batch) {
                String code = found.get(r.bizNo);
                if (code != null && !code.isBlank()) {
                    filled += ledger.fillBizCode(r.id, code);
                }
            }
            after = batch.getLast().id;
        } while (batch.size() == batchSize);
        if (filled > 0) {
            log.info("ledger biz_code backfilled for {} journals", filled);
        }
        return filled;
    }
}
