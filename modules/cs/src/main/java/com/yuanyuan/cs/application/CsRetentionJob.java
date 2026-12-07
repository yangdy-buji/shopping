package com.yuanyuan.cs.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.user.api.LegalHoldApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 客服工单到期匿名化（隐私与合规“留存期限”：客服工单、对话与邮件往来结案后 2 年；一期收尾 A1，变更 iteration-4 #308）：
 * 已关闭 / 已解决超过 2 年的工单匿名化标题与时间线正文并删除站外联系方式；法律保留（工单 legal_hold = 1、legal_hold 表的 CASE /
 * USER 范围）跳过，解除后下一轮处理。每轮最多 500 张。
 */
@Component
@Profile("worker")
class CsRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(CsRetentionJob.class);

    static final String NAME = "cs.retention-anonymize";
    static final Duration RETENTION = Duration.ofDays(730);

    private final JdbcClient jdbc;
    private final CsPrivacyHandler privacy;
    private final GuestContacts contacts;
    private final LegalHoldApi holds;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    CsRetentionJob(
            JdbcClient jdbc,
            CsPrivacyHandler privacy,
            GuestContacts contacts,
            LegalHoldApi holds,
            JobHeartbeat heartbeat,
            Clock clock) {
        this.jdbc = jdbc;
        this.privacy = privacy;
        this.contacts = contacts;
        this.holds = holds;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 47 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        anonymizeBefore(clock.instant());
        heartbeat.success(NAME);
    }

    int anonymizeBefore(Instant now) {
        LocalDateTime cutoff = LocalDateTime.ofInstant(now.minus(RETENTION), ZoneOffset.UTC);
        List<CaseRef> due = jdbc.sql("""
                        SELECT case_no, requester_type, requester_id FROM cs_case
                         WHERE status IN ('CLOSED', 'RESOLVED') AND resolved_at < :cutoff AND legal_hold = 0
                           AND subject <> :r
                         ORDER BY resolved_at LIMIT 500""")
                .param("cutoff", cutoff)
                .param("r", CsPrivacyHandler.REDACTED)
                .query(CaseRef.class)
                .list();
        int n = 0;
        LocalDateTime ts = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        for (CaseRef c : due) {
            if (privacy.caseHeld(c.caseNo())
                    || ("BUYER".equals(c.requesterType())
                            && holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(c.requesterId())))) {
                continue;
            }
            // 逐条隔离（变更 iteration-5 #828）：一张工单匿名化失败不中断后面的，第二天再试
            try {
                privacy.anonymizeCase(c.caseNo(), ts);
                contacts.delete(c.caseNo());
                n++;
            } catch (RuntimeException e) {
                log.error(
                        "cs retention anonymize failed: case={} cause={}",
                        c.caseNo(),
                        e.getClass().getSimpleName());
            }
        }
        return n;
    }

    record CaseRef(String caseNo, String requesterType, long requesterId) {}
}
