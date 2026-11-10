package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.job.JobDeadlineSupport;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** 交易两个截止任务的大盘支持（变更 iteration-5 #532、#533）：逐单方法与任务相同。 */
@Configuration(proxyBeanMethods = false)
class TradeJobDeadlines {

    private static Optional<Instant> oldest(JdbcClient jdbc, String sql, Instant now) {
        return jdbc.sql(sql)
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC));
    }

    private static boolean exists(JdbcClient jdbc, String sql, String no) {
        return jdbc.sql(sql).param("no", no).query(Long.class).single() > 0;
    }

    @Bean
    JobDeadlineSupport payTimeoutDeadline(JdbcClient jdbc, OrderCloseService closer) {
        return new JobDeadlineSupport() {
            @Override
            public String job() {
                return PayTimeoutCloseJob.NAME;
            }

            @Override
            public Optional<Instant> oldestDue(Instant now) {
                return oldest(
                        jdbc,
                        "SELECT MIN(pay_deadline) FROM parent_order WHERE pay_status = 'UNPAID' AND biz_type = 'NORMAL'"
                                + " AND pay_deadline <= :now HAVING MIN(pay_deadline) IS NOT NULL",
                        now);
            }

            /** bizNo = 父单号。 */
            @Override
            public ReplayOutcome replay(String bizNo) {
                if (!exists(jdbc, "SELECT COUNT(*) FROM parent_order WHERE parent_order_no = :no", bizNo)) {
                    return ReplayOutcome.NOT_FOUND;
                }
                return switch (closer.close(bizNo, CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null)) {
                    case CLOSED -> ReplayOutcome.EXECUTED;
                    case ALREADY_DONE -> ReplayOutcome.ALREADY_DONE;
                    default -> ReplayOutcome.NOT_DUE;
                };
            }
        };
    }

    @Bean
    JobDeadlineSupport autoCompleteDeadline(
            JdbcClient jdbc, OrderCompletionService completion, TransactionTemplate tx) {
        return new JobDeadlineSupport() {
            @Override
            public String job() {
                return AutoCompleteJob.NAME;
            }

            @Override
            public Optional<Instant> oldestDue(Instant now) {
                return oldest(
                        jdbc,
                        "SELECT MIN(auto_complete_at) FROM trade_order WHERE status = 'SHIPPED' AND auto_complete_held = 0"
                                + " AND auto_complete_at <= :now HAVING MIN(auto_complete_at) IS NOT NULL",
                        now);
            }

            /** bizNo = 子单号。 */
            @Override
            public ReplayOutcome replay(String bizNo) {
                if (!exists(jdbc, "SELECT COUNT(*) FROM trade_order WHERE order_no = :no", bizNo)) {
                    return ReplayOutcome.NOT_FOUND;
                }
                if (Boolean.TRUE.equals(tx.execute(s -> completion.completeIfDue(bizNo)))) {
                    return ReplayOutcome.EXECUTED;
                }
                return exists(
                                jdbc,
                                "SELECT COUNT(*) FROM trade_order WHERE order_no = :no AND status = 'SHIPPED'",
                                bizNo)
                        ? ReplayOutcome.NOT_DUE
                        : ReplayOutcome.ALREADY_DONE;
            }
        };
    }
}
