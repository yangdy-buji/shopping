package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.user.api.PrivacyRequestStatus;
import com.yuanyuan.user.domain.PrivacyRules;
import com.yuanyuan.user.infrastructure.PrivacyRequestMapper;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 隐私定时任务（worker；一期收尾 A1，设计变更 iteration-4 #307、#308）：
 * <ul>
 *   <li>user.privacy-due-reminder（每小时）：进行中请求在生效截止（延期后取延期截止）前 7 天内、尚未提醒的，给运营邮箱发一次
 *       PRIVACY_REQUEST_DUE_SOON，写 due_reminded_at（延期时清空，按新截止再提醒一次）；扫 idx_status_due + 读时判定；</li>
 *   <li>user.privacy-retention（每日）：按“留存期限”删除本模块到期数据——验证码与改邮箱记录 30 天、设备登录记录过期 1 年、风控合并身份关联 1 年未出现、被新记录取代
 *       4 年以上的同意证据、已结束 24 个月的隐私请求与任务。处于法律保留（USER）的账号跳过。分批删除。</li>
 * </ul>
 */
@Component
@Profile("worker")
class PrivacyJobs {

    static final String DUE_REMINDER = "user.privacy-due-reminder";
    static final String RETENTION = "user.privacy-retention";

    static final Duration OTP_RETENTION = Duration.ofDays(30);
    static final Duration SESSION_RETENTION = Duration.ofDays(365);
    static final Duration CONSENT_RETENTION = Duration.ofDays(4 * 365);
    static final Duration REQUEST_RETENTION = Duration.ofDays(730);

    private final PrivacyRequestMapper requests;
    private final PrivacyMails mails;
    private final JdbcClient jdbc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    PrivacyJobs(
            PrivacyRequestMapper requests, PrivacyMails mails, JdbcClient jdbc, JobHeartbeat heartbeat, Clock clock) {
        this.requests = requests;
        this.mails = mails;
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 13 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = DUE_REMINDER, lockAtMostFor = "PT10M")
    public void remindDue() {
        remindDueBefore(clock.instant());
        heartbeat.success(DUE_REMINDER);
    }

    int remindDueBefore(Instant now) {
        LocalDateTime limit = ldt(now.plus(PrivacyRules.DUE_REMINDER_LEAD));
        // 截止可能被延期推后：先按 due_at 粗筛（索引），再按生效截止读时判定
        List<PrivacyRequestRow> candidates = requests.selectList(new QueryWrapper<PrivacyRequestRow>()
                .in("status", PrivacyRequestStatus.RECEIVED.name(), PrivacyRequestStatus.IN_PROGRESS.name())
                .le("due_at", limit)
                .isNull("due_reminded_at")
                .last("LIMIT 200"));
        int sent = 0;
        for (PrivacyRequestRow r : candidates) {
            Instant due = PrivacyRules.effectiveDue(instant(r.dueAt), instant(r.extendedDueAt));
            if (due.isAfter(now.plus(PrivacyRules.DUE_REMINDER_LEAD))) {
                continue;
            }
            int n = requests.update(
                    null,
                    new UpdateWrapper<PrivacyRequestRow>()
                            .set("due_reminded_at", ldt(now))
                            .eq("id", r.id)
                            .isNull("due_reminded_at"));
            if (n == 1 && mails.dueSoon(r, due)) {
                sent++;
            }
        }
        return sent;
    }

    @Scheduled(cron = "0 41 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = RETENTION, lockAtMostFor = "PT30M")
    public void purge() {
        purgeAsOf(clock.instant());
        heartbeat.success(RETENTION);
    }

    int purgeAsOf(Instant now) {
        int total = 0;
        total += batch("DELETE FROM otp_challenge WHERE created_at < :cutoff LIMIT 1000", now.minus(OTP_RETENTION));
        total += batch(
                "DELETE FROM risk_identity_link WHERE last_seen_at < :cutoff LIMIT 1000", now.minus(SESSION_RETENTION));
        // 改邮箱流程：撤销窗口 7 天之后再保留到 30 天
        total += batch(
                "DELETE FROM email_change_request WHERE created_at < :cutoff LIMIT 1000", now.minus(OTP_RETENTION));
        total += batch("""
                DELETE FROM auth_session
                 WHERE expires_at < :cutoff
                   AND NOT EXISTS (SELECT 1 FROM legal_hold h WHERE h.scope_type = 'USER'
                                   AND h.scope_id = CAST(auth_session.account_id AS CHAR) AND h.released_at IS NULL)
                 LIMIT 1000""", now.minus(SESSION_RETENTION));
        // 同意证据：只删被同一主体、同一用途的新记录取代且超过 4 年的旧证据（当前有效的证据保留）
        total += batch("""
                DELETE r FROM consent_record r
                  JOIN (SELECT o.id FROM consent_record o
                         WHERE o.created_at < :cutoff
                           AND EXISTS (SELECT 1 FROM consent_record n WHERE n.subject_type = o.subject_type
                                       AND n.subject_id = o.subject_id AND n.purpose = o.purpose AND n.created_at > o.created_at)
                           AND NOT EXISTS (SELECT 1 FROM legal_hold h WHERE h.scope_type = 'USER' AND o.subject_type = 'USER'
                                           AND h.scope_id = o.subject_id AND h.released_at IS NULL)
                         LIMIT 1000) x ON x.id = r.id""", now.minus(CONSENT_RETENTION));
        total += batch("""
                DELETE t FROM privacy_task t
                  JOIN (SELECT request_no FROM privacy_request WHERE status IN ('COMPLETED', 'REJECTED')
                         AND completed_at < :cutoff LIMIT 1000) x ON x.request_no = t.request_no""", now.minus(REQUEST_RETENTION));
        total += batch("""
                DELETE FROM privacy_request WHERE status IN ('COMPLETED', 'REJECTED') AND completed_at < :cutoff
                   AND NOT EXISTS (SELECT 1 FROM privacy_task t WHERE t.request_no = privacy_request.request_no)
                 LIMIT 1000""", now.minus(REQUEST_RETENTION));
        return total;
    }

    private int batch(String sql, Instant cutoff) {
        int total = 0;
        int n;
        do {
            n = jdbc.sql(sql).param("cutoff", ldt(cutoff)).update();
            total += n;
        } while (n > 0);
        return total;
    }

    private static LocalDateTime ldt(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
