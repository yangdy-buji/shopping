package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.Page;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffDirectoryApi.Change;
import com.yuanyuan.user.api.StaffSessionRevoker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 员工对账（变更 5-#785，规格 §7.7，计划 Task 6）：PASSPORT 模式下每 15 分钟按 {@code updatedSince = 上次成功时间 - 5 分钟}
 * 分页拉取 Passport 成员，逐个 {@link StaffDirectoryApi#applyMember}（没有影子账号的按登录同一套规则关联或新建，并回写外部 ID），
 * 映射为 DISABLED 的成员在 applyMember 提交之后经 {@link StaffSessionRevoker} 写删会话标记并删除其全部会话（不论本轮状态是否变化，删会话幂等；标记使并发进行中的登录作废）。兜住漏掉的事件。
 * 角色变更（规格 §12 第 4 条，事件关闭时也要生效）：按影子账号上记的“角色 + 状态”指纹判定（{@link StaffDirectoryApi#accessChanged}），
 * 变了即删会话，删成功后才记下新指纹；只是 updatedAt 变化（如外部 ID 回写）不删。角色<b>内容</b>（权限）变更不改成员的 updatedAt，
 * 对账看不到，只能靠事件（runbook “已知限制”）。
 *
 * <ul>
 *   <li>游标存本模块的 {@code staff_reconcile_state}（sys_config 归属 config 模块且可在后台改）。没有记录 = 首次运行，全量拉取。
 *       记的是本轮开始时间，不是结束时间：本轮进行中 Passport 上发生的变更下一轮还会拉到；
 *   <li>先拉完全部页再处理：applyMember 回写外部 ID 会改动 Passport 侧的 updatedAt，边拉边处理时按页码翻页可能漏掉成员；
 *   <li>拉取失败（{@link PassportApi.PassportCallException}）或处理中出现非业务异常（数据库、锁冲突重试后仍失败）：抛出，不推进游标，
 *       下一轮从同一时间重拉（applyMember 幂等）；
 *   <li>单个成员的业务冲突（{@link BizException}，如同邮箱已关联别的 sub、邮箱不合法）：数据问题，重拉也不会自愈，记 ERROR（只含
 *       sub 前 8 位与错误码，不含邮箱）并计入逐条失败；与事件路径一样退而 {@link StaffDirectoryApi#applyStatus} 只同步状态（停用照删会话、
 *       角色指纹照比较），资料（邮箱、姓名）在 Passport 侧再有变更或下次登录时再同步；不阻塞游标；
 *   <li>删会话失败：记 ERROR、继续处理其余成员，但本轮不推进游标，下一轮重拉时补删；本轮最后抛出（不报心跳成功），监控据此告警；
 *   <li>翻页超过 {@value #MAX_PAGES} 页：记 ERROR 并抛出，不推进游标。
 * </ul>
 *
 * <p>LOCAL 模式什么都不做（不访问 Passport），只上报心跳，避免大盘长期显示超期。任务 bean 只在 worker 角色存在。
 */
@Component
@Profile("worker")
public class StaffReconcileJob {

    public static final String NAME = "user.staff-reconcile";

    /** Passport 成员接口单页上限。 */
    public static final int PAGE_SIZE = 500;

    /** 翻页上限（10 万成员）：远超员工规模，只防 total 异常时无限翻页。 */
    static final int MAX_PAGES = 200;

    static final Duration OVERLAP = Duration.ofMinutes(5);

    private static final Logger log = LoggerFactory.getLogger(StaffReconcileJob.class);

    private final PassportApi passport;
    private final StaffDirectoryApi directory;
    private final StaffSessionRevoker revoker;
    private final StaffAuthProperties props;
    private final JdbcClient jdbc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    public StaffReconcileJob(
            PassportApi passport,
            StaffDirectoryApi directory,
            StaffSessionRevoker revoker,
            StaffAuthProperties props,
            JdbcClient jdbc,
            JobHeartbeat heartbeat,
            Clock clock) {
        this.passport = passport;
        this.directory = directory;
        this.revoker = revoker;
        this.props = props;
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 11/15 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT14M")
    public void run() {
        if (props.staffMode() == StaffMode.PASSPORT) {
            reconcile();
        }
        heartbeat.success(NAME);
    }

    /**
     * 一轮员工对账：从上次成功时间（减重叠窗口）起分页拉 Passport 成员，逐个同步资料与状态（资料冲突时只同步状态，计为失败）；
     * 停用的或角色变化的删其会话，删成功后才记下新的角色指纹。有删会话失败时不推进游标并抛出（本轮记失败，下一轮补删），否则记下本轮开始时间。
     */
    private void reconcile() {
        Instant started = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant last = lastSuccess();
        Instant since = last == null ? null : last.minus(OVERLAP);
        List<PassportMember> members = fetchAll(since);
        int skipped = 0;
        int revoked = 0;
        int revokeFailed = 0;
        for (PassportMember m : members) {
            Change change;
            boolean failed = false;
            try {
                change = directory.applyMember(m);
            } catch (BizException e) {
                // 资料冲突（如新邮箱已被别的账号占用）：资料不同步，但状态照同步、角色变化照判定（同事件路径），停用不能因此卡住。
                // 仍计为逐条失败（数据问题要有人处理），游标照常推进
                skipped++;
                failed = true;
                JobRound.itemFailed();
                log.error(
                        "staff reconcile member profile not applied, syncing status only: sub={} error={}",
                        StaffDirectoryService.shortSub(m.sub()),
                        e.errorCode().code());
                Optional<Change> status =
                        directory.applyStatus(m.sub(), m.accountEnabled(), m.status(), m.externalId());
                if (status.isEmpty()) {
                    continue;
                }
                Change c = status.get();
                change = new Change(c.accountId(), c.statusChanged(), c.newStatus(), directory.accessChanged(m));
            }
            // 停用的一律删会话（不只看本轮状态是否变化）：上一轮删会话失败时，本轮状态已不再变化，仍要补删；没有会话时是空操作。
            // 角色指纹变化（事件关闭时的角色变更）同样删会话，删成功后才记下新指纹，删失败下一轮还能再看到变化。
            // applyMember / applyStatus 自开事务，返回时已提交：此时删会话，不会出现同步回滚而会话已删
            boolean disabled = "DISABLED".equals(change.newStatus());
            if (disabled || change.accessChanged()) {
                try {
                    revoker.revoke(change.accountId());
                    if (change.accessChanged()) {
                        directory.acknowledgeAccess(m);
                    }
                    revoked++;
                } catch (RuntimeException e) {
                    revokeFailed++;
                    if (!failed) {
                        JobRound.itemFailed();
                    }
                    log.error(
                            "staff reconcile session revoke failed: accountId={} sub={} cause={}",
                            change.accountId(),
                            StaffDirectoryService.shortSub(m.sub()),
                            e.getClass().getSimpleName());
                    continue;
                }
            }
            if (!failed) {
                JobRound.item();
            }
        }
        if (revokeFailed > 0) {
            // 不推进游标：下一轮会再拉到这些成员并补删会话。本轮不报成功（抛出，心跳与 job_status 变红）：
            // 对账停滞时监控不能仍是绿的
            log.error(
                    "staff reconcile cursor not advanced, session revoke failed: since={} members={} revokeFailed={}",
                    since,
                    members.size(),
                    revokeFailed);
            throw new IllegalStateException("staff reconcile cursor held back: revokeFailed=" + revokeFailed);
        }
        saveLastSuccess(started);
        log.info(
                "staff reconcile done: since={} members={} skipped={} revoked={}",
                since,
                members.size(),
                skipped,
                revoked);
    }

    private List<PassportMember> fetchAll(Instant since) {
        List<PassportMember> all = new ArrayList<>();
        for (int page = 0; page < MAX_PAGES; page++) {
            Page<PassportMember> p = passport.members(since, null, null, page, PAGE_SIZE);
            all.addAll(p.items());
            if (p.items().size() < PAGE_SIZE || (long) (page + 1) * PAGE_SIZE >= p.total()) {
                return all;
            }
        }
        // 防止 Passport 返回的 total 异常时无限翻页；不推进游标，下一轮重拉
        log.error("staff reconcile aborted, page limit reached: since={} pages={}", since, MAX_PAGES);
        throw new IllegalStateException("staff reconcile page limit reached: " + MAX_PAGES);
    }

    private Instant lastSuccess() {
        return jdbc.sql("SELECT last_success_at FROM staff_reconcile_state WHERE job = :job")
                .param("job", NAME)
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC))
                .orElse(null);
    }

    private void saveLastSuccess(Instant at) {
        jdbc.sql("""
                        INSERT INTO staff_reconcile_state (job, last_success_at, updated_at)
                        VALUES (:job, :at, UTC_TIMESTAMP(3))
                        ON DUPLICATE KEY UPDATE last_success_at = VALUES(last_success_at), updated_at = VALUES(updated_at)""")
                .param("job", NAME)
                .param("at", LocalDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }
}
