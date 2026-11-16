package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffDirectoryApi.Change;
import com.yuanyuan.user.api.StaffDirectoryApi.Staff;
import com.yuanyuan.user.api.UserError;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 影子账号目录（变更 5-#785，计划 Task 4，规格 §7.3）：PASSPORT 模式，Passport 服务端调用用 mock 替换。
 *
 * <ul>
 *   <li>新建影子账号的占位密码 {@code !passport} 永远匹配不上，本地登录失败；
 *   <li>迁移前的本地账号按邮箱关联一次，已有别的 {@code idp_subject} 时拒绝并告警（Review Focus 5）；
 *   <li>同一 sub 并发首次登录只建一个影子账号（唯一索引 + 重读）；
 *   <li>外部 ID 回写是异步的，失败不影响解析；
 *   <li>PASSPORT 模式下本地账号与角色写操作返回 409（应急账号的本地重置除外）。
 * </ul>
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
class StaffDirectoryIntegrationTest {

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
    StaffDirectoryApi directory;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    AuthApi auth;

    @Autowired
    JdbcClient jdbc;

    final List<ILoggingEvent> logs = new CopyOnWriteArrayList<>();
    final AppenderBase<ILoggingEvent> capture = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent e) {
            logs.add(e);
        }
    };

    @BeforeEach
    void attachLogCapture() {
        capture.start();
        logger().addAppender(capture);
    }

    @AfterEach
    void detachLogCapture() {
        logger().detachAppender(capture);
    }

    static Logger logger() {
        return (Logger) LoggerFactory.getLogger("com.yuanyuan.user.application.StaffDirectoryService");
    }

    static String sub() {
        return UUID.randomUUID().toString();
    }

    static String email(String tag) {
        return tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
    }

    /** 迁移前的本地账号（PASSPORT 模式下 createAccount 被拒，直接写库）。 */
    long localAccount(String email, String idpSubject) {
        long id = ThreadLocalRandom.current().nextLong(1_000_000_000L, Long.MAX_VALUE);
        jdbc.sql("""
                        INSERT INTO admin_account (id, login_email, password_hash, name, idp_subject, status,
                          must_change_password, version, created_at, updated_at)
                        VALUES (:id, :email, 'argon-hash', 'Local', :sub, 'ACTIVE', 0, 0, NOW(3), NOW(3))""")
                .param("id", id)
                .param("email", email)
                .param("sub", idpSubject)
                .update();
        return id;
    }

    Map<String, Object> row(long id) {
        return jdbc.sql("SELECT * FROM admin_account WHERE id = :id")
                .param("id", id)
                .query()
                .singleRow();
    }

    static PassportMember member(String sub, String email, String name, boolean enabled, String status) {
        return new PassportMember(
                sub, "u-" + sub.substring(0, 6), email, name, enabled, status, null, List.of(), Instant.now());
    }

    @Test
    void resolveCreatesShadowWithUnusablePassword() {
        String sub = sub();
        String email = email("new");

        Staff s = directory.resolveForLogin(sub, email.toUpperCase(), "New Staff");

        assertThat(s.status()).isEqualTo("ACTIVE");
        assertThat(s.name()).isEqualTo("New Staff");
        Map<String, Object> r = row(s.accountId());
        assertThat(r.get("idp_subject")).isEqualTo(sub);
        assertThat(r.get("login_email")).isEqualTo(email);
        assertThat(r.get("password_hash")).isEqualTo("!passport");
        assertThat(r.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) r.get("must_change_password")).intValue()).isZero();
        assertThat(r.get("mfa_secret_enc")).isNull();
        // TINYINT(1)：驱动读成 Boolean
        assertThat(r.get("break_glass")).isEqualTo(false);

        for (String password : new String[] {"!passport", "", "anything-at-all-123"}) {
            assertThatThrownBy(() -> auth.adminLogin(new AuthApi.AdminLoginCommand(email, password, null, null)))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.errorCode()).isEqualTo(UserError.AUTH_LOGIN_FAILED));
        }
        verify(passport, timeout(5000)).putExternalId(sub, s.accountId());
        assertThat(directory.findBySubject(sub)).contains(s);
        assertThat(directory.findBySubject(sub())).isEmpty();
    }

    @Test
    void resolveLinksPreMigrationAccountByEmailOnce() {
        String email = email("pre");
        long id = localAccount(email, null);
        String sub = sub();

        Staff first = directory.resolveForLogin(sub, email.toUpperCase(), "Linked Name");
        assertThat(first.accountId()).isEqualTo(id);
        assertThat(row(id).get("idp_subject")).isEqualTo(sub);
        // 关联不改原账号的密码哈希（回滚窗口内本地登录仍可用）
        assertThat(row(id).get("password_hash")).isEqualTo("argon-hash");

        Staff again = directory.resolveForLogin(sub, email, "Linked Name");
        assertThat(again.accountId()).isEqualTo(id);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE login_email = :e")
                        .param("e", email)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        verify(passport, timeout(5000).atLeastOnce()).putExternalId(sub, id);
    }

    @Test
    void resolveRejectsEmailOwnedByAnotherSubject() {
        String email = email("owned");
        String owner = sub();
        long id = localAccount(email, owner);
        String intruder = sub();

        assertThatThrownBy(() -> directory.resolveForLogin(intruder, email, "Intruder"))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(UserError.USER_STAFF_SUBJECT_CONFLICT);
                    assertThat(e.category().httpStatus()).isEqualTo(409);
                });

        assertThat(row(id).get("idp_subject")).isEqualTo(owner);
        assertThat(directory.findBySubject(intruder)).isEmpty();
        List<ILoggingEvent> errors =
                logs.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
        assertThat(errors).hasSize(1);
        String msg = errors.get(0).getFormattedMessage();
        assertThat(msg)
                .contains(owner.substring(0, 8))
                .contains(intruder.substring(0, 8))
                .doesNotContain(owner)
                .doesNotContain(intruder)
                .doesNotContain(email)
                .contains(com.yuanyuan.common.pii.PiiMasker.maskEmail(email));
        verify(passport, never()).putExternalId(eq(intruder), anyLong());
    }

    @Test
    void applyMemberMapsSuspendedAndDisabledToDisabled() {
        String sub = sub();
        String email = email("sync");
        Staff s = directory.resolveForLogin(sub, email, "Sync");
        int auditsBefore = syncAudits(s.accountId());

        Change suspended = directory.applyMember(member(sub, email, "Sync", true, "SUSPENDED"));
        assertThat(suspended).isEqualTo(new Change(s.accountId(), true, "DISABLED"));
        assertThat(row(s.accountId()).get("status")).isEqualTo("DISABLED");
        assertThat(syncAudits(s.accountId())).isEqualTo(auditsBefore + 1);

        Change accountDisabled = directory.applyMember(member(sub, email, "Sync", false, "ACTIVE"));
        assertThat(accountDisabled).isEqualTo(new Change(s.accountId(), false, "DISABLED"));
        assertThat(syncAudits(s.accountId())).isEqualTo(auditsBefore + 1);

        String newEmail = email("renamed");
        Change back = directory.applyMember(member(sub, newEmail.toUpperCase(), "Renamed", true, "ACTIVE"));
        // 状态是角色指纹的一部分：基线记在 DISABLED（第一次看到时），恢复为 ACTIVE 也算访问变化（调用方删会话后才记新指纹）
        assertThat(back).isEqualTo(new Change(s.accountId(), true, "ACTIVE", true));
        Map<String, Object> r = row(s.accountId());
        assertThat(r.get("status")).isEqualTo("ACTIVE");
        assertThat(r.get("login_email")).isEqualTo(newEmail);
        assertThat(r.get("name")).isEqualTo("Renamed");
        assertThat(syncAudits(s.accountId())).isEqualTo(auditsBefore + 2);
        assertThat(directory.findBySubject(sub)).contains(new Staff(s.accountId(), "ACTIVE", "Renamed"));
    }

    @Test
    void applyMemberCreatesMissingShadowAndWritesBackOnlyWhenExternalIdDiffers() {
        String sub = sub();
        String email = email("recon");

        Change created = directory.applyMember(member(sub, email, "Recon", true, "SUSPENDED"));
        assertThat(created.newStatus()).isEqualTo("DISABLED");
        assertThat(row(created.accountId()).get("idp_subject")).isEqualTo(sub);
        assertThat(row(created.accountId()).get("password_hash")).isEqualTo("!passport");
        verify(passport, timeout(5000)).putExternalId(sub, created.accountId());

        String sub2 = sub();
        String email2 = email("linked");
        Staff s2 = directory.resolveForLogin(sub2, email2, "Linked");
        verify(passport, timeout(5000)).putExternalId(sub2, s2.accountId());
        PassportMember known = new PassportMember(
                sub2, "u2", email2, "Linked", true, "ACTIVE", String.valueOf(s2.accountId()), List.of(), Instant.now());
        directory.applyMember(known);
        // externalId 已一致：不再回写（等一会儿确认没有第二次调用）
        verify(passport, timeout(1000).times(1)).putExternalId(sub2, s2.accountId());
    }

    @Test
    void applyMemberRejectsEmailTakenByAnotherAccount() {
        String takenEmail = email("taken");
        String other = sub();
        long otherId = localAccount(takenEmail, other);
        String sub = sub();
        Staff s = directory.resolveForLogin(sub, email("mine"), "Mine");

        assertThatThrownBy(() -> directory.applyMember(member(sub, takenEmail, "Mine", true, "ACTIVE")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(UserError.USER_STAFF_SUBJECT_CONFLICT));
        assertThat(row(otherId).get("idp_subject")).isEqualTo(other);
        assertThat(row(s.accountId()).get("login_email")).isNotEqualTo(takenEmail);
        assertThat(logs.stream().filter(e -> e.getLevel() == Level.ERROR).map(ILoggingEvent::getFormattedMessage))
                .isNotEmpty()
                .allSatisfy(m -> assertThat(m).doesNotContain(takenEmail).doesNotContain(sub));
    }

    /** 应急账号永不按邮箱关联到 Passport sub：拒绝并告警，账号保持未关联。 */
    @Test
    void resolveRefusesToLinkBreakGlassAccount() {
        String email = email("bg");
        long id = localAccount(email, null);
        jdbc.sql("UPDATE admin_account SET break_glass = 1 WHERE id = :id")
                .param("id", id)
                .update();
        String sub = sub();

        assertThatThrownBy(() -> directory.resolveForLogin(sub, email, "Break Glass"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(UserError.USER_STAFF_SUBJECT_CONFLICT));
        assertThatThrownBy(() -> directory.applyMember(member(sub, email, "Break Glass", true, "ACTIVE")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(UserError.USER_STAFF_SUBJECT_CONFLICT));

        assertThat(row(id).get("idp_subject")).isNull();
        assertThat(directory.findBySubject(sub)).isEmpty();
        assertThat(logs.stream().filter(e -> e.getLevel() == Level.ERROR).map(ILoggingEvent::getFormattedMessage))
                .hasSize(2)
                .allSatisfy(m -> assertThat(m)
                        .contains(com.yuanyuan.common.pii.PiiMasker.maskEmail(email))
                        .contains(sub.substring(0, 8))
                        .doesNotContain(email)
                        .doesNotContain(sub));
        verify(passport, never()).putExternalId(eq(sub), anyLong());
    }

    int syncAudits(long accountId) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'system:account:sync' AND target_id = :id")
                .param("id", String.valueOf(accountId))
                .query(Integer.class)
                .single();
    }

    @Test
    void localWritesRejectedInPassportMode() {
        long id = localAccount(email("guard"), null);
        List<Runnable> writes = List.of(
                () -> accounts.createAccount(new AdminAccountApi.CreateAccountCommand(email("c"), "C", Set.of(1L), 1L)),
                () -> accounts.assignRoles(id, Set.of(1L), 1L),
                () -> accounts.saveRole(new AdminAccountApi.SaveRoleCommand(null, "r-" + sub(), Set.of(), 1L)),
                () -> accounts.resetCredentials(id, 1L),
                () -> accounts.disable(id, 1L),
                () -> accounts.enable(id, 1L));
        for (Runnable w : writes) {
            assertThatThrownBy(w::run).isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.errorCode()).isEqualTo(UserError.USER_MANAGED_BY_PASSPORT);
                assertThat(e.category().httpStatus()).isEqualTo(409);
            });
        }
        assertThat(DefaultMessages.find("USER_MANAGED_BY_PASSPORT", List.of()))
                .contains(UserError.USER_MANAGED_BY_PASSPORT.defaultMessage());
        assertThat(row(id).get("status")).isEqualTo("ACTIVE");

        // 应急账号的本地重置除外
        jdbc.sql("UPDATE admin_account SET break_glass = 1 WHERE id = :id")
                .param("id", id)
                .update();
        AdminAccountApi.CreatedAccount reset = accounts.resetCredentials(id, 1L);
        assertThat(reset.initialPassword()).isNotBlank();
        assertThat(row(id).get("password_hash")).isNotEqualTo("argon-hash");
    }

    @Test
    void uniqueIndexAllowsManyNullSubjects() {
        long a = localAccount(email("null-a"), null);
        long b = localAccount(email("null-b"), null);
        assertThat(row(a).get("idp_subject")).isNull();
        assertThat(row(b).get("idp_subject")).isNull();

        String sub = sub();
        localAccount(email("dup-a"), sub);
        assertThatThrownBy(() -> localAccount(email("dup-b"), sub)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void concurrentFirstLoginsCreateOneShadow() throws Exception {
        String sub = sub();
        String email = email("race");
        int n = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Staff>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return directory.resolveForLogin(sub, email, "Race");
                }));
            }
            start.countDown();
            List<Long> ids = new ArrayList<>();
            for (Future<Staff> f : results) {
                ids.add(f.get().accountId());
            }
            assertThat(ids).containsOnly(ids.get(0));
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE idp_subject = :s")
                        .param("s", sub)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Test
    void externalIdWriteBackFailureDoesNotBreakResolution() {
        doThrow(new PassportApi.PassportCallException(503, "unavailable", null, null))
                .when(passport)
                .putExternalId(anyString(), anyLong());
        String sub = sub();
        String email = email("wb");

        Staff s = directory.resolveForLogin(sub, email, "Write Back");

        assertThat(s.status()).isEqualTo("ACTIVE");
        verify(passport, timeout(5000)).putExternalId(sub, s.accountId());
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(5))
                .until(() -> logs.stream().anyMatch(e -> e.getLevel() == Level.WARN));
        assertThat(logs.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage))
                .allSatisfy(m -> assertThat(m)
                        .contains(sub.substring(0, 8))
                        .doesNotContain(sub)
                        .doesNotContain(email));
    }
}
