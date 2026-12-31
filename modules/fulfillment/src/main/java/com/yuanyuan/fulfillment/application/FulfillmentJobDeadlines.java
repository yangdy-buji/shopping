package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.job.JobDeadlineSupport;
import com.yuanyuan.common.site.SiteContext;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 发货超期与延迟回复截止的大盘支持（变更 iteration-5 #532、#533）。逐单方法在 DelayService（与任务同一判定）。bizNo = 发货单号。
 */
@Configuration(proxyBeanMethods = false)
class FulfillmentJobDeadlines {

    private static Optional<Instant> oldest(JdbcClient jdbc, String sql, Instant now) {
        return jdbc.sql(sql)
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC));
    }

    @Bean
    JobDeadlineSupport shipOverdueDeadline(JdbcClient jdbc, DelayService delays) {
        return new JobDeadlineSupport() {
            @Override
            public String job() {
                return FulfillmentJobs.SHIP_OVERDUE;
            }

            /** 已过发货期限、还没发通知的发货单（已发通知的期限已顺延）。 */
            @Override
            public Optional<Instant> oldestDue(Instant now) {
                return oldest(
                        jdbc,
                        "SELECT MIN(current_ship_by) FROM delivery_order WHERE status IN ("
                                + DelayService.unshippedSql()
                                + ") AND delay_notice_status NOT IN ('SENT', 'CANCELLED') AND current_ship_by <= :now"
                                // 中国站没登记新日期的不发通知，不算任务积压（cn-#166）
                                + (SiteContext.chinaSite()
                                        ? " AND registered_new_ship_by > '"
                                                + LocalDate.ofInstant(now, SiteContext.businessZone()) + "'"
                                        : "")
                                + " HAVING MIN(current_ship_by) IS NOT NULL",
                        now);
            }

            @Override
            public ReplayOutcome replay(String bizNo) {
                return delays.replayNotice(bizNo);
            }
        };
    }

    @Bean
    JobDeadlineSupport delayConsentDeadline(JdbcClient jdbc, DelayService delays) {
        return new JobDeadlineSupport() {
            @Override
            public String job() {
                return FulfillmentJobs.DELAY_CONSENT;
            }

            @Override
            public Optional<Instant> oldestDue(Instant now) {
                return oldest(
                        jdbc,
                        "SELECT MIN(consent_deadline_at) FROM delivery_delay_notice WHERE response IS NULL"
                                + " AND consent_deadline_at <= :now HAVING MIN(consent_deadline_at) IS NOT NULL",
                        now);
            }

            @Override
            public ReplayOutcome replay(String bizNo) {
                return delays.replayConsent(bizNo);
            }
        };
    }
}
