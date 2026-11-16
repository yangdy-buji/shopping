package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.Page;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffSessionRevoker;
import com.yuanyuan.user.application.StaffReconcileJob;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 员工对账（变更 5-#785，计划 Task 6，规格 §7.7）：PASSPORT 模式，Passport 服务端调用用 mock 替换。任务 bean 只在 worker 角色存在，
 * 这里在 web 上下文里按类创建（同 FulfillmentFlowIntegrationTest），直接调用 {@code run()}，不经调度。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.auth.staff-mode=PASSPORT",
            "shop.passport.issuer=http://127.0.0.1:1/unused",
            "shop.passport.client-id=shopping-admin",
            "shop.passport.client-secret=test-secret"
        })
@ActiveProfiles({"web", "test"})
class StaffReconcileIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }
    }

    @MockitoBean
    PassportApi passport;

    @Autowired
    ApplicationContext context;

    @Autowired
    StaffDirectoryApi directory;

    @Autowired
    AuthApi auth;

    @Autowired
    JdbcClient jdbc;

    StaffReconcileJob job;

    @BeforeEach
    void freshJob() {
        jdbc.sql("DELETE FROM staff_reconcile_state").update();
        reset(passport);
        job = context.getAutowireCapableBeanFactory().createBean(StaffReconcileJob.class);
    }

    static String sub() {
        return UUID.randomUUID().toString();
    }

    static String email(String tag) {
        return tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
    }

    static PassportMember member(String sub, String email, String name, boolean enabled, String status) {
        return new PassportMember(
                sub, "u-" + sub.substring(0, 6), email, name, enabled, status, null, List.of(), Instant.now());
    }

    /** 已回写过外部 ID 的成员（externalId = 本地 ID，不再触发异步回写，便于逐轮重新打桩）。 */
    static PassportMember member(String sub, String email, String name, long id, List<String> roles) {
        return new PassportMember(
                sub, "u-" + sub.substring(0, 6), email, name, true, "ACTIVE", String.valueOf(id), roles, Instant.now());
    }

    static Page<PassportMember> page(int page, long total, PassportMember... items) {
        return new Page<>(List.of(items), page, StaffReconcileJob.PAGE_SIZE, total);
    }

    void members(Instant since, Page<PassportMember> first) {
        when(passport.members(eq(since), isNull(), isNull(), eq(0), anyInt())).thenReturn(first);
    }

    /** 任意 updatedSince 都返回这一页（多轮对账，游标逐轮推进）。 */
    void membersAnySince(Page<PassportMember> first) {
        when(passport.members(any(), isNull(), isNull(), eq(0), anyInt())).thenReturn(first);
    }

    long session(long accountId) {
        return auth.recordLogin(new AuthApi.RecordLoginCommand(
                        "ADMIN",
                        accountId,
                        "sid-" + UUID.randomUUID(),
                        null,
                        "JUnit",
                        "127.0.0.1",
                        Instant.now().plus(Duration.ofHours(1)),
                        true))
                .authSessionId();
    }

    /**
     * 登录建影子账号，并等它异步回写外部 ID 结束：回写在另一个线程里调用 mock，与随后的 when(...) 打桩并发时 Mockito 可能打错调用。
     */
    long login(String sub, String email, String name) {
        long id = directory.resolveForLogin(sub, email, name).accountId();
        verify(passport, timeout(5000)).putExternalId(sub, id);
        return id;
    }

    /** 对账同步后回写外部 ID 也是异步的：用例结束前等它完成，免得落到下一个用例的打桩上。 */
    void awaitWriteBack(String sub) {
        verify(passport, timeout(5000).atLeast(2)).putExternalId(eq(sub), anyLong());
    }

    Map<String, Object> accountBySubject(String sub) {
        return jdbc.sql("SELECT * FROM admin_account WHERE idp_subject = :sub")
                .param("sub", sub)
                .query()
                .singleRow();
    }

    Instant cursor() {
        return jdbc.sql("SELECT last_success_at FROM staff_reconcile_state WHERE job = :job")
                .param("job", StaffReconcileJob.NAME)
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC))
                .orElse(null);
    }

    void setCursor(Instant at) {
        jdbc.sql("""
                        INSERT INTO staff_reconcile_state (job, last_success_at, updated_at)
                        VALUES (:job, :at, UTC_TIMESTAMP(3))""")
                .param("job", StaffReconcileJob.NAME)
                .param("at", LocalDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    @Test
    void newMemberGetsShadowBeforeFirstLogin() {
        String sub = sub();
        String email = email("new");
        members(null, page(0, 1, member(sub, email, "New Staff", true, "ACTIVE")));

        Instant before = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        job.run();

        Map<String, Object> row = accountBySubject(sub);
        assertThat(row.get("login_email")).isEqualTo(email);
        assertThat(row.get("name")).isEqualTo("New Staff");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(row.get("password_hash")).isEqualTo("!passport");
        long id = ((Number) row.get("id")).longValue();
        verify(passport, timeout(5000)).putExternalId(sub, id);
        // 首次运行没有上次成功时间：全量拉取（updatedSince = null），成功后记下本轮开始时间
        verify(passport).members(isNull(), isNull(), isNull(), eq(0), eq(StaffReconcileJob.PAGE_SIZE));
        assertThat(cursor()).isNotNull().isAfterOrEqualTo(before.minusSeconds(1));
    }

    @Test
    void missedSuspensionIsCaughtAndSessionsRevoked() {
        String sub = sub();
        String email = email("suspended");
        long id = login(sub, email, "Active Staff");
        long authSession = auth.recordLogin(new AuthApi.RecordLoginCommand(
                        "ADMIN",
                        id,
                        "sid-" + UUID.randomUUID(),
                        null,
                        "JUnit",
                        "127.0.0.1",
                        Instant.now().plus(Duration.ofHours(1)),
                        true))
                .authSessionId();

        Instant last = Instant.now().minus(Duration.ofMinutes(15)).truncatedTo(ChronoUnit.MILLIS);
        setCursor(last);
        Instant since = last.minus(Duration.ofMinutes(5));
        members(since, page(0, 1, member(sub, email, "Active Staff", true, "SUSPENDED")));

        job.run();

        assertThat(accountBySubject(sub).get("status")).isEqualTo("DISABLED");
        // 经 StaffSessionRevoker 删会话：写了删会话标记，并发进行中的登录会被作废
        assertThat(context.getBean(StaffSessionRevoker.class).revokedSince(id, last))
                .isTrue();
        assertThat(jdbc.sql("SELECT revoked_at IS NOT NULL FROM auth_session WHERE id = :id")
                        .param("id", authSession)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(cursor()).isAfter(last);
        awaitWriteBack(sub);
    }

    @Test
    void failedRevokeIsRetriedOnTheNextRun() {
        String sub = sub();
        String email = email("revoke");
        long id = login(sub, email, "Active Staff");
        long authSession = auth.recordLogin(new AuthApi.RecordLoginCommand(
                        "ADMIN",
                        id,
                        "sid-" + UUID.randomUUID(),
                        null,
                        "JUnit",
                        "127.0.0.1",
                        Instant.now().plus(Duration.ofHours(1)),
                        true))
                .authSessionId();
        members(null, page(0, 1, member(sub, email, "Active Staff", true, "SUSPENDED")));

        // 第一轮：删会话失败（如 Redis 抖动）。状态已同步为 DISABLED，但游标不推进
        StaffSessionRevoker real = context.getBean(StaffSessionRevoker.class);
        StaffSessionRevoker failingOnce = new StaffSessionRevoker() {
            @Override
            public void revoke(long accountId) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public boolean revokedSince(long accountId, Instant since) {
                return real.revokedSince(accountId, since);
            }
        };
        // 游标被压住：本轮不报成功（心跳不能在对账停滞时仍是绿的，M3）
        assertThatThrownBy(jobWith(failingOnce)::run).isInstanceOf(IllegalStateException.class);

        assertThat(accountBySubject(sub).get("status")).isEqualTo("DISABLED");
        assertThat(revoked(authSession)).isFalse();
        assertThat(cursor()).isNull();

        // 第二轮：状态不再变化，仍按 DISABLED 补删会话，然后推进游标
        job.run();

        assertThat(revoked(authSession)).isTrue();
        assertThat(cursor()).isNotNull();
        awaitWriteBack(sub);
    }

    StaffReconcileJob jobWith(StaffSessionRevoker revoker) {
        return new StaffReconcileJob(
                passport,
                directory,
                revoker,
                context.getBean(StaffAuthProperties.class),
                jdbc,
                context.getBean(JobHeartbeat.class),
                Clock.systemUTC());
    }

    boolean revoked(long authSessionId) {
        return jdbc.sql("SELECT revoked_at IS NOT NULL FROM auth_session WHERE id = :id")
                .param("id", authSessionId)
                .query(Boolean.class)
                .single();
    }

    @Test
    void emailAndNameSynced() {
        String sub = sub();
        long id = login(sub, email("old"), "Old Name");
        String newEmail = email("renamed");
        members(null, page(0, 1, member(sub, newEmail, "New Name", true, "ACTIVE")));

        job.run();

        Map<String, Object> row = accountBySubject(sub);
        assertThat(((Number) row.get("id")).longValue()).isEqualTo(id);
        assertThat(row.get("login_email")).isEqualTo(newEmail);
        assertThat(row.get("name")).isEqualTo("New Name");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        awaitWriteBack(sub);
    }

    @Test
    void memberConflictIsSkippedAndCursorStillAdvances() {
        // 同邮箱的本地账号已关联别的 sub：数据问题，不会自愈，跳过并记 ERROR，不阻塞游标
        String taken = email("taken");
        login(sub(), taken, "Holder");
        String okSub = sub();
        members(
                null,
                page(
                        0,
                        2,
                        member(sub(), taken, "Intruder", true, "ACTIVE"),
                        member(okSub, email("ok"), "Fine", true, "ACTIVE")));

        job.run();

        assertThat(accountBySubject(okSub).get("status")).isEqualTo("ACTIVE");
        assertThat(cursor()).isNotNull();
        verify(passport, timeout(5000)).putExternalId(eq(okSub), anyLong());
    }

    @Test
    void memberConflictStillSyncsSuspensionAndRevokes() {
        // 已有影子账号的成员换成了别人占用的邮箱，同时被暂停（事件漏了）：资料不同步，但状态照同步、会话照删（同事件路径，I2）
        String taken = email("taken");
        login(sub(), taken, "Holder");
        String sub = sub();
        long id = login(sub, email("mine"), "Mover");
        long authSession = session(id);
        members(null, page(0, 1, member(sub, taken, "Mover", true, "SUSPENDED")));

        job.run();

        Map<String, Object> row = accountBySubject(sub);
        assertThat(row.get("status")).isEqualTo("DISABLED");
        assertThat(row.get("login_email")).isNotEqualTo(taken);
        assertThat(revoked(authSession)).isTrue();
        assertThat(cursor()).isNotNull();
    }

    @Test
    void roleChangeRevokesSessionsButUnrelatedUpdateDoesNot() {
        // 事件关闭时对账也要让角色变更生效（I7）：按上次同步的“角色 + 状态”指纹判断，不按 updatedAt
        String sub = sub();
        String email = email("roles");
        long id = login(sub, email, "Role Walker");
        long first = session(id);

        // 第一次看到该成员：只记基线，不删会话
        membersAnySince(page(0, 1, member(sub, email, "Role Walker", id, List.of("ops", "cs"))));
        job.run();
        assertThat(revoked(first)).isFalse();
        assertThat(accountBySubject(sub).get("passport_access_fp")).isNotNull();

        // 只是 updatedAt 变了（如外部 ID 回写）、角色顺序不同：不删会话
        membersAnySince(page(0, 1, member(sub, email, "Role Walker", id, List.of("cs", "ops"))));
        job.run();
        assertThat(revoked(first)).isFalse();

        // 角色变了：删会话
        membersAnySince(page(0, 1, member(sub, email, "Role Walker", id, List.of("cs"))));
        job.run();
        assertThat(revoked(first)).isTrue();
        assertThat(context.getBean(StaffSessionRevoker.class)
                        .revokedSince(id, Instant.now().minusSeconds(60)))
                .isTrue();

        // 新指纹已记下：下一轮同样的角色不再删重新登录后的会话
        long second = session(id);
        job.run();
        assertThat(revoked(second)).isFalse();
    }

    @Test
    void failedRevokeOnRoleChangeIsNotForgotten() {
        // 删会话失败时不能把新指纹记下：否则下一轮指纹相同、永远不会再删
        String sub = sub();
        String email = email("roles-retry");
        long id = login(sub, email, "Retry");
        membersAnySince(page(0, 1, member(sub, email, "Retry", id, List.of("ops"))));
        job.run();
        long authSession = session(id);

        membersAnySince(page(0, 1, member(sub, email, "Retry", id, List.of("finance"))));
        StaffSessionRevoker real = context.getBean(StaffSessionRevoker.class);
        StaffSessionRevoker failing = new StaffSessionRevoker() {
            @Override
            public void revoke(long accountId) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public boolean revokedSince(long accountId, Instant since) {
                return real.revokedSince(accountId, since);
            }
        };
        assertThatThrownBy(jobWith(failing)::run).isInstanceOf(IllegalStateException.class);
        assertThat(revoked(authSession)).isFalse();

        job.run();
        assertThat(revoked(authSession)).isTrue();
    }

    @Test
    void partialFailureDoesNotAdvanceCursor() {
        Instant last = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MILLIS);
        setCursor(last);
        Instant since = last.minus(Duration.ofMinutes(5));
        long total = StaffReconcileJob.PAGE_SIZE + 1L;
        PassportMember[] full = new PassportMember[StaffReconcileJob.PAGE_SIZE];
        for (int i = 0; i < full.length; i++) {
            full[i] = member(sub(), email("bulk"), "Bulk", true, "ACTIVE");
        }
        members(since, page(0, total, full));
        when(passport.members(eq(since), isNull(), isNull(), eq(1), anyInt()))
                .thenThrow(new PassportCallException(503, "http_503", null, null));

        assertThatThrownBy(job::run).isInstanceOf(PassportCallException.class);

        assertThat(cursor()).isEqualTo(last);
        // 先拉完全部页再处理：第二页失败时一个成员都没动
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE idp_subject = :sub")
                        .param("sub", full[0].sub())
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void localModeDoesNotRun() {
        StaffReconcileJob local = new StaffReconcileJob(
                passport,
                directory,
                context.getBean(StaffSessionRevoker.class),
                new StaffAuthProperties(StaffMode.LOCAL, new StaffAuthProperties.BreakGlass()),
                jdbc,
                context.getBean(JobHeartbeat.class),
                Clock.systemUTC());

        local.run();

        verifyNoInteractions(passport);
        assertThat(cursor()).isNull();
    }
}
