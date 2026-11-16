package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.app.StaffImportRunner;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.testing.MutableClock;
import com.yuanyuan.user.api.StaffImportApi;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 员工迁移命令（变更 5-#785，计划 Task 10，规格 §8–§9）：staff-import 角色的上下文，真实 MySQL；Passport 用 JDK HttpServer 模拟
 * 令牌、导入、单成员查询与激活接口。模拟的导入接口按请求算出报告（新建或按 externalId 更新），正式导入时登记成员，供 verify 查询。
 *
 * <p>{@link StaffImportRunner} 会 System.exit，这里用 mock 替换，直接调用 {@link StaffImportApi}。上下文为 PASSPORT 模式
 * （clear-local-mfa 只在 PASSPORT 模式下执行）；dry-run / execute / verify 与模式无关。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.auth.staff-mode=PASSPORT",
            "shop.passport.client-id=shopping-admin",
            "shop.passport.client-secret=s3cret",
            "shop.passport.redirect-uri=https://admin.example.test/api/admin/v1/auth/passport/callback",
            "shop.passport.post-logout-redirect-uri=https://admin.example.test/login",
            "shop.passport.console-url=https://passport.example.test"
        })
@ActiveProfiles({"staff-import", "test"})
class StaffImportIntegrationTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Random RANDOM = new SecureRandom();
    static final String HASH = "$argon2id$v=19$m=65536,t=3,p=1$c2FsdC1zdGFmZi1pbXBvcnQ$aGFzaC1zdGFmZi1pbXBvcnQtdGVzdA";
    static final HttpServer PASSPORT;
    static final Path REPORT_DIR;

    /** 收到的导入请求（dryRun 参数 + 请求体原文）。 */
    record ImportCall(boolean dryRun, String body) {}

    static final List<ImportCall> IMPORTS = new CopyOnWriteArrayList<>();
    static final List<String> ACTIVATIONS = new CopyOnWriteArrayList<>();
    /** 模拟 Passport 的成员：sub → 成员 JSON。 */
    static final Map<String, ObjectNode> MEMBERS = new ConcurrentHashMap<>();
    /** 这些邮箱在 Passport 有同名账号且未决：正式导入返回 409 import_undecided（请求里带了对应决定的除外）。 */
    static final Set<String> COLLIDING = ConcurrentHashMap.newKeySet();

    static {
        try {
            REPORT_DIR = Files.createTempDirectory("staff-import-test");
            PASSPORT = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            PASSPORT.createContext("/", StaffImportIntegrationTest::handle);
            PASSPORT.start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String issuer() {
        return "http://127.0.0.1:" + PASSPORT.getAddress().getPort();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("shop.passport.issuer", StaffImportIntegrationTest::issuer);
        r.add("shop.staff-import.report-dir", REPORT_DIR::toString);
    }

    @AfterAll
    static void stop() {
        PASSPORT.stop(0);
    }

    // ---------------------------------------------------------------- Passport 桩

    static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getQuery();
        String prefix = "/api/service/apps/shopping";
        try {
            if (path.equals("/oauth2/token")) {
                respond(ex, 200, "{\"access_token\":\"svc\",\"token_type\":\"Bearer\",\"expires_in\":300}");
            } else if (path.equals(prefix + "/import") && "POST".equals(ex.getRequestMethod())) {
                boolean dryRun = !"dryRun=false".equals(query);
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                IMPORTS.add(new ImportCall(dryRun, body));
                importResponse(ex, dryRun, JSON.readTree(body));
            } else if (path.startsWith(prefix + "/members/") && path.endsWith("/activation")) {
                String sub = path.substring((prefix + "/members/").length(), path.length() - "/activation".length());
                ACTIVATIONS.add(sub);
                ex.sendResponseHeaders(204, -1);
                ex.close();
            } else if (path.equals(prefix + "/members")) {
                ObjectNode page =
                        JSON.createObjectNode().put("page", 0).put("size", 500).put("total", MEMBERS.size());
                ArrayNode items = page.putArray("items");
                MEMBERS.values().forEach(items::add);
                respond(ex, 200, JSON.writeValueAsString(page));
            } else if (path.startsWith(prefix + "/members/")) {
                ObjectNode m = MEMBERS.get(path.substring((prefix + "/members/").length()));
                if (m == null) {
                    respond(ex, 404, "{\"error\":\"member_not_found\"}");
                } else {
                    respond(ex, 200, JSON.writeValueAsString(m));
                }
            } else {
                respond(ex, 404, "{\"error\":\"not_found\"}");
            }
        } catch (RuntimeException e) {
            respond(ex, 500, "{\"error\":\"stub_failure\"}");
        }
    }

    /** 迷你版 Passport 导入：预设按 presetIds，其余为 local-<id>；持有 system:account / system:role 的另加两个预设。 */
    static void importResponse(HttpExchange ex, boolean dryRun, JsonNode req) throws IOException {
        Map<String, String> presets = new ConcurrentHashMap<>();
        req.path("presetIds")
                .properties()
                .forEach(e -> presets.put(e.getKey(), e.getValue().asString()));
        ObjectNode report = JSON.createObjectNode();
        ArrayNode wouldCreate = report.putArray("wouldCreate");
        ArrayNode wouldUpdate = report.putArray("wouldUpdate");
        report.putArray("wouldLink");
        ArrayNode skipped = report.putArray("skipped");
        ArrayNode collisions = report.putArray("collisions");
        report.putArray("invalid");
        ArrayNode undecided = report.putArray("undecided");
        report.putArray("presetDiffs");
        ArrayNode mapping = report.putArray("roleMapping");
        ArrayNode result = report.putArray("result");
        ArrayNode activations = report.putArray("needsActivation");
        report.putArray("presetProblems");
        for (JsonNode role : req.path("roles")) {
            String id = role.path("localId").asString();
            mapping.addObject()
                    .put("localId", Long.parseLong(id))
                    .put("roleKey", presets.getOrDefault(id, "local-" + id))
                    .put("preset", presets.containsKey(id));
        }
        Map<String, String> decisions = new ConcurrentHashMap<>();
        for (JsonNode d : req.path("decisions")) {
            decisions.put(d.path("email").asString(), d.path("action").asString());
        }
        List<Runnable> apply = new ArrayList<>();
        for (JsonNode a : req.path("accounts")) {
            String externalId = a.path("externalId").asString();
            String email = a.path("email").asString();
            String sub = "sub-" + externalId;
            boolean exists = MEMBERS.containsKey(sub);
            if (COLLIDING.contains(email) && !exists) {
                String decision = decisions.get(email);
                collisions
                        .addObject()
                        .put("email", email)
                        .put("existingUsername", "someone")
                        .put("existingAdmin", false)
                        .put("decision", decision);
                if (decision == null) {
                    undecided.add(email);
                } else {
                    skipped.add(email);
                    result.addObject()
                            .put("externalId", externalId)
                            .putNull("sub")
                            .put("action", "skipped");
                }
                continue;
            }
            (exists ? wouldUpdate : wouldCreate)
                    .addObject()
                    .put("externalId", externalId)
                    .put("email", email)
                    .put("username", email);
            boolean mustChange = a.path("mustChangePassword").asBoolean(false);
            if (mustChange) {
                ObjectNode act =
                        activations.addObject().put("externalId", externalId).put("email", email);
                if (exists || !dryRun) {
                    act.put("sub", sub);
                } else {
                    act.putNull("sub");
                }
            }
            result.addObject()
                    .put("externalId", externalId)
                    .put("sub", sub)
                    .put("action", exists ? "updated" : "created");
            apply.add(() -> MEMBERS.put(sub, member(sub, email, a, presets)));
        }
        if (dryRun) {
            report.set("result", JSON.createArrayNode());
            respond(ex, 200, JSON.writeValueAsString(report));
        } else if (!undecided.isEmpty()) {
            report.put("error", "import_undecided");
            report.set("result", JSON.createArrayNode());
            respond(ex, 409, JSON.writeValueAsString(report));
        } else {
            apply.forEach(Runnable::run);
            respond(ex, 200, JSON.writeValueAsString(report));
        }
    }

    static ObjectNode member(String sub, String email, JsonNode a, Map<String, String> presets) {
        ObjectNode m = JSON.createObjectNode();
        boolean active = a.path("active").asBoolean();
        m.put("sub", sub)
                .put("username", email)
                .put("email", email)
                .put("name", a.path("name").asString())
                .put("accountEnabled", active)
                .put("status", active ? "ACTIVE" : "SUSPENDED")
                .put("externalId", a.path("externalId").asString())
                .put("updatedAt", Instant.now().toString());
        ArrayNode roles = m.putArray("roles");
        for (JsonNode id : a.path("roleLocalIds")) {
            roles.add(presets.getOrDefault(id.asString(), "local-" + id.asString()));
        }
        List<String> perms = new ArrayList<>();
        a.path("permissions").forEach(p -> perms.add(p.asString()));
        if (perms.contains("system:account")) {
            roles.add("members_admin");
        }
        if (perms.contains("system:role")) {
            roles.add("roles_admin");
        }
        return m;
    }

    static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    // ---------------------------------------------------------------- 上下文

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

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.now());
        }
    }

    @MockitoBean
    StaffImportRunner runner;

    @Autowired
    StaffImportApi command;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    SecretCipher cipher;

    @Autowired
    MutableClock clock;

    final List<String> logs = new CopyOnWriteArrayList<>();
    final AppenderBase<ILoggingEvent> capture = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent e) {
            logs.add(e.getFormattedMessage());
        }
    };

    @BeforeEach
    void reset() throws IOException {
        clock.set(Instant.now());
        IMPORTS.clear();
        ACTIVATIONS.clear();
        MEMBERS.clear();
        COLLIDING.clear();
        jdbc.sql("DELETE FROM admin_account_role").update();
        jdbc.sql("DELETE FROM admin_account").update();
        jdbc.sql("DELETE FROM staff_reconcile_state").update();
        jdbc.sql("DELETE FROM operation_log WHERE action LIKE 'system:account:%'")
                .update();
        try (Stream<Path> files = Files.list(REPORT_DIR)) {
            for (Path p : files.toList()) {
                Files.delete(p);
            }
        }
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        capture.start();
        root.addAppender(capture);
    }

    @AfterEach
    void detach() {
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(capture);
    }

    // ---------------------------------------------------------------- 用例

    @Test
    void dryRunWritesReportWithoutSecrets() throws Exception {
        String totp = "KRUGS4ZANFZSAYJAONSWG4TFOQQGM33S"; // 20 字节，与 Totp.newSecret 相同长度
        Staff s = staff(Opt.withTotp(totp), 2L);

        Run r = run("--dry-run");

        assertThat(r.code()).as(r.out()).isZero();
        // 请求确实带上了原样的哈希与解密后的密钥（经 TLS 送进 Passport）
        assertThat(IMPORTS).hasSize(1);
        ImportCall call = IMPORTS.getFirst();
        assertThat(call.dryRun()).isTrue();
        JsonNode account = accountIn(call, s.id());
        assertThat(account.path("passwordHash").asString()).isEqualTo(HASH);
        assertThat(account.path("totpSecret").asString()).isEqualTo(totp);
        assertThat(account.path("roleLocalIds").get(0).asLong()).isEqualTo(2L);
        assertThat(account.path("permissions").size()).isPositive();
        assertThat(JSON.readTree(call.body()).path("presetIds").path("29").asString())
                .isEqualTo("legal");
        // 报告文件、终端与日志都没有密钥和哈希
        Path report = latestReport();
        String content = Files.readString(report);
        assertThat(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(report)))
                .isEqualTo("rw-------");
        assertThat(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(REPORT_DIR)))
                .isEqualTo("rwx------");
        assertThat(content).contains(String.valueOf(s.id())).contains("wouldCreate");
        assertThat(content).doesNotContain(totp).doesNotContain(HASH).doesNotContain("argon2");
        assertThat(r.out()).doesNotContain(totp).doesNotContain(HASH).doesNotContain(s.email());
        assertThat(r.out()).contains(report.toString());
        assertThat(String.join("\n", logs)).doesNotContain(totp).doesNotContain(HASH);
        // 试运行不写 idp_subject
        assertThat(subjectOf(s.id())).isNull();
    }

    @Test
    void executeWritesIdpSubjects() {
        Staff a = staff(Opt.plain(), 3L);
        Staff b = staff(Opt.disabled(), 4L);

        Run r = run("--execute");

        assertThat(r.code()).as(r.out()).isZero();
        assertThat(IMPORTS).singleElement().extracting(ImportCall::dryRun).isEqualTo(false);
        assertThat(subjectOf(a.id())).isEqualTo("sub-" + a.id());
        assertThat(subjectOf(b.id())).isEqualTo("sub-" + b.id());
        assertThat(accountIn(IMPORTS.getFirst(), b.id()).path("active").asBoolean())
                .isFalse();
        // 记下切换时间（回滚窗口起点）
        assertThat(jdbc.sql("SELECT COUNT(*) FROM staff_reconcile_state WHERE job = 'user.staff-import.cutover'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        // 一条汇总审计（SYSTEM 操作者）
        String detail = jdbc.sql("SELECT CAST(detail AS CHAR) FROM operation_log WHERE action = 'system:account:import'"
                        + " AND account_type = 'SYSTEM'")
                .query(String.class)
                .single();
        assertThat(JSON.readTree(detail).path("created").asInt()).isEqualTo(2);
        assertThat(JSON.readTree(detail).path("subjectsWritten").asInt()).isEqualTo(2);
    }

    @Test
    void rerunIsSafe() {
        Staff a = staff(Opt.plain(), 3L);
        Staff b = staff(Opt.plain(), 4L);
        assertThat(run("--execute").code()).isZero();

        Run again = run("--execute");
        assertThat(again.code()).as(again.out()).isZero();
        assertThat(subjectOf(a.id())).isEqualTo("sub-" + a.id());

        // 本地已写的 sub 与 Passport 返回的不同：报错，不覆盖
        jdbc.sql("UPDATE admin_account SET idp_subject = 'other-sub' WHERE id = :id")
                .param("id", b.id())
                .update();
        Run conflict = run("--execute");
        assertThat(conflict.code()).isEqualTo(StaffImportApi.FAILED);
        assertThat(conflict.out()).contains(String.valueOf(b.id()));
        assertThat(subjectOf(b.id())).isEqualTo("other-sub");
        assertThat(subjectOf(a.id())).isEqualTo("sub-" + a.id());
    }

    @Test
    void verifyDetectsPermissionDiff() {
        Staff a = staff(Opt.plain(), 2L, 4L);
        Staff b = staff(Opt.plain(), 3L);
        assertThat(run("--execute").code()).isZero();

        Run clean = run("--verify");
        assertThat(clean.code()).as(clean.out()).isZero();

        // Passport 上少了一个角色：角色与权限并集都有差异
        MEMBERS.get("sub-" + a.id()).putArray("roles").add("self_ops");
        // 本地被停用：状态差异
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE id = :id")
                .param("id", b.id())
                .update();
        // Passport 上多出一个本地没有的成员：人数差异
        MEMBERS.put(
                "stranger-0001",
                JSON.createObjectNode()
                        .put("sub", "stranger-0001")
                        .put("email", "stranger@staff.test")
                        .put("accountEnabled", true)
                        .put("status", "ACTIVE"));
        Run diff = run("--verify");
        assertThat(diff.code()).as(diff.out()).isEqualTo(StaffImportApi.FAILED);
        assertThat(diff.out())
                .contains("account=" + a.id() + " roles")
                .contains("account=" + a.id() + " permissions")
                .contains("cs:case")
                .contains("account=" + b.id() + " status")
                .contains("passport_only: local=none passport=sub=stranger")
                .contains("passportMembers=3");
        assertThat(diff.out()).doesNotContain(a.email());
    }

    @Test
    void breakGlassAccountsExcluded() {
        Staff bg = staff(Opt.emergency(), 1L);
        Staff normal = staff(Opt.plain(), 3L);

        assertThat(run("--execute").code()).isZero();

        JsonNode accounts = JSON.readTree(IMPORTS.getFirst().body()).path("accounts");
        List<String> ids = new ArrayList<>();
        accounts.forEach(n -> ids.add(n.path("externalId").asString()));
        assertThat(ids).containsExactly(String.valueOf(normal.id()));
        assertThat(subjectOf(bg.id())).isNull();
        assertThat(run("--verify").code()).isZero();
    }

    @Test
    void clearLocalMfaKeepsBreakGlass() {
        Staff bg = staff(Opt.emergency(), 1L);
        Staff normal = staff(Opt.withTotp("MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U"), 3L);
        assertThat(run("--execute").code()).isZero();

        // 回滚窗口内：拒绝
        Run early = run("--clear-local-mfa", "--confirm=CLEAR");
        assertThat(early.code()).as(early.out()).isEqualTo(StaffImportApi.FAILED);
        assertThat(hasMfa(normal.id())).isTrue();

        clock.advance(Duration.ofDays(31));
        // 确认字样不对：拒绝
        Run wrong = run(new BufferedReader(new StringReader("clear\n")), "--clear-local-mfa");
        assertThat(wrong.code()).isEqualTo(StaffImportApi.FAILED);
        assertThat(hasMfa(normal.id())).isTrue();

        Run ok = run(new BufferedReader(new StringReader("CLEAR\n")), "--clear-local-mfa");
        assertThat(ok.code()).as(ok.out()).isZero();
        assertThat(hasMfa(normal.id())).isFalse();
        assertThat(hasMfa(bg.id())).isTrue();
        assertThat(ok.out()).contains("Recorded cutover time: ");
        String detail = jdbc.sql("SELECT CAST(detail AS CHAR) FROM operation_log"
                        + " WHERE action = 'system:account:mfa-clear' AND account_type = 'SYSTEM'")
                .query(String.class)
                .single();
        assertThat(JSON.readTree(detail).path("count").asInt()).isEqualTo(1);
        assertThat(JSON.readTree(detail).path("forceWindow").asBoolean()).isFalse();
        // 本地角色表不动
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_account_role")
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void clearLocalMfaWithoutCutoverNeedsForceWindow() {
        Staff normal = staff(Opt.withTotp("MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U"), 3L);
        assertThat(run("--clear-local-mfa", "--confirm=CLEAR").code()).isEqualTo(StaffImportApi.FAILED);
        assertThat(hasMfa(normal.id())).isTrue();
        assertThat(run("--clear-local-mfa", "--confirm=CLEAR", "--force-window").code())
                .isZero();
        assertThat(hasMfa(normal.id())).isFalse();
    }

    @Test
    void undecidedCollisionStopsExecute() throws Exception {
        Staff a = staff(Opt.plain(), 3L);
        Staff clash = staff(Opt.plain(), 4L);
        COLLIDING.add(clash.email());

        Run refused = run("--execute");

        assertThat(refused.code()).as(refused.out()).isEqualTo(StaffImportApi.FAILED);
        assertThat(refused.out()).contains("undecided").contains(PiiMasker.maskEmail(clash.email()));
        assertThat(refused.out()).doesNotContain(clash.email());
        assertThat(subjectOf(a.id())).isNull();
        assertThat(subjectOf(clash.id())).isNull();
        // 报告文件带完整名单，供写映射文件
        assertThat(Files.readString(latestReport())).contains(clash.email());

        // 写进映射文件后重跑：通过
        Path decisions = Files.createTempFile(REPORT_DIR.getParent(), "decisions", ".txt");
        Files.writeString(decisions, "# 决定\n\n" + clash.email() + " skip\n");
        Run ok = run("--execute", "--decisions=" + decisions);
        assertThat(ok.code()).as(ok.out()).isZero();
        JsonNode sent = JSON.readTree(IMPORTS.getLast().body()).path("decisions");
        assertThat(sent.get(0).path("email").asString()).isEqualTo(clash.email());
        assertThat(sent.get(0).path("action").asString()).isEqualTo("skip");
        assertThat(subjectOf(a.id())).isEqualTo("sub-" + a.id());
        assertThat(subjectOf(clash.id())).isNull();
    }

    @Test
    void sendActivationsForAccountsWithoutUsablePassword() {
        Staff temp = staff(Opt.temporaryPassword(), 3L);
        staff(Opt.plain(), 3L);
        assertThat(run("--execute").code()).isZero();
        IMPORTS.clear();

        Run r = run("--send-activations");

        assertThat(r.code()).as(r.out()).isZero();
        assertThat(ACTIVATIONS).containsExactly("sub-" + temp.id());
        // 只为取名单的试运行不带密钥
        JsonNode account = accountIn(IMPORTS.getFirst(), temp.id());
        assertThat(IMPORTS.getFirst().dryRun()).isTrue();
        assertThat(account.path("passwordHash").isNull()
                        || account.path("passwordHash").isMissingNode())
                .isTrue();
    }

    @Test
    void usageErrors() {
        assertThat(run().code()).isEqualTo(StaffImportApi.USAGE);
        assertThat(run("--dry-run", "--execute").code()).isEqualTo(StaffImportApi.USAGE);
        assertThat(run("--bogus").code()).isEqualTo(StaffImportApi.USAGE);
        assertThat(run("--dry-run", "--spring.profiles.active=staff-import").code())
                .isZero();
    }

    // ---------------------------------------------------------------- 辅助

    record Staff(long id, String email) {}

    record Opt(boolean active, boolean mustChange, boolean breakGlass, String totp) {
        static Opt plain() {
            return new Opt(true, false, false, null);
        }

        static Opt disabled() {
            return new Opt(false, false, false, null);
        }

        static Opt temporaryPassword() {
            return new Opt(true, true, false, null);
        }

        static Opt emergency() {
            return new Opt(true, false, true, "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        }

        static Opt withTotp(String totp) {
            return new Opt(true, false, false, totp);
        }
    }

    record Run(int code, String out) {}

    @Test
    void executeInPassportModeRequiresAllowPostCutover() {
        Run refused = runExactly(new BufferedReader(new StringReader("")), List.of("--execute"));
        assertThat(refused.code()).isEqualTo(StaffImportApi.USAGE);
        assertThat(refused.out()).contains("--allow-post-cutover");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM staff_reconcile_state WHERE job = 'user.staff-import.cutover'")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    Run run(String... args) {
        return run(new BufferedReader(new StringReader("")), args);
    }

    /**
     * 本类的上下文是 PASSPORT 模式（clear-local-mfa 要求），而 PASSPORT 模式下 --execute 须显式加 --allow-post-cutover（M7）：
     * 这里替用例补上；不带该参数时的拒绝见 {@link #executeInPassportModeRequiresAllowPostCutover}。
     */
    Run run(BufferedReader in, String... args) {
        List<String> all = new java.util.ArrayList<>(List.of(args));
        if (all.contains("--execute")) {
            all.add("--allow-post-cutover");
        }
        return runExactly(in, all);
    }

    Run runExactly(BufferedReader in, List<String> args) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code;
        try (PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8)) {
            code = command.run(args, in, out);
        }
        return new Run(code, buf.toString(StandardCharsets.UTF_8));
    }

    Staff staff(Opt opt, long... roleIds) {
        long id = 9_000_000_000L + RANDOM.nextInt(1_000_000_000);
        String email = "staff-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
        jdbc.sql("INSERT INTO admin_account (id, login_email, password_hash, name, mfa_secret_enc, status,"
                        + " must_change_password, break_glass, version, created_at, updated_at)"
                        + " VALUES (:id, :email, :hash, :name, :mfa, :status, :mc, :bg, 0, UTC_TIMESTAMP(3),"
                        + " UTC_TIMESTAMP(3))")
                .param("id", id)
                .param("email", email)
                .param("hash", HASH)
                .param("name", "Staff " + id)
                .param(
                        "mfa",
                        opt.totp() == null ? null : cipher.encrypt(opt.totp().getBytes(StandardCharsets.UTF_8)))
                .param("status", opt.active() ? "ACTIVE" : "DISABLED")
                .param("mc", opt.mustChange() ? 1 : 0)
                .param("bg", opt.breakGlass() ? 1 : 0)
                .update();
        for (long roleId : roleIds) {
            jdbc.sql("INSERT INTO admin_account_role (account_id, role_id) VALUES (:a, :r)")
                    .param("a", id)
                    .param("r", roleId)
                    .update();
        }
        return new Staff(id, email);
    }

    String subjectOf(long id) {
        return jdbc.sql("SELECT idp_subject FROM admin_account WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    boolean hasMfa(long id) {
        return jdbc.sql("SELECT mfa_secret_enc IS NOT NULL FROM admin_account WHERE id = :id")
                .param("id", id)
                .query(Boolean.class)
                .single();
    }

    static JsonNode accountIn(ImportCall call, long id) {
        for (JsonNode a : JSON.readTree(call.body()).path("accounts")) {
            if (a.path("externalId").asString().equals(String.valueOf(id))) {
                return a;
            }
        }
        throw new AssertionError("account " + id + " not in import request");
    }

    static Path latestReport() throws IOException {
        try (Stream<Path> files = Files.list(REPORT_DIR)) {
            return files.filter(p -> p.getFileName().toString().startsWith("report-"))
                    .max(Comparator.comparing(p -> p.toFile().lastModified()))
                    .orElseThrow(() -> new AssertionError("no report file"));
        }
    }
}
