package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.config.api.JobOpsApi;
import com.yuanyuan.events.product.PriceApprovalRequested;
import com.yuanyuan.notification.api.NotificationSendApi;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 U3（内容与后台配置，变更 iteration-5 #240–#258）端到端：真实 HTTP、MySQL、Redis。定时任务的 worker 侧（代理、锁、拦截器）由
 * {@code app/ops/ManualJobRunnerTest} 覆盖，这里以 JobOpsApi 代替 worker 走通表上的状态流转。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.messaging.routes.email=capture",
            "shop.notification.ops-email=ops@example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AdminContentOpsIntegrationTest {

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
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    static class CapturingEmailSender implements ChannelProvider {
        final List<OutboundMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public MessageChannel channel() {
            return MessageChannel.EMAIL;
        }

        @Override
        public String code() {
            return "capture";
        }

        @Override
        public Capabilities capabilities() {
            return new Capabilities(true, true);
        }

        @Override
        public SendReceipt send(OutboundMessage message) {
            sent.add(message);
            return new SendReceipt(MessageChannel.EMAIL, "test", "<" + sent.size() + "@test>");
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JobOpsApi jobs;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    CapturingEmailSender mail;

    @Autowired
    NotificationSendApi sender;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    TransactionTemplate tx;

    Browser admin;

    @BeforeAll
    void login() throws Exception {
        admin = new Browser();
        JsonNode first = body(admin.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = admin.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 定时任务

    @Test
    @Order(1)
    void jobDashboardManualRunAndLifecycle() throws Exception {
        jobs.register(List.of(
                new JobOpsApi.JobRegistration("demo.safe", "0 * * * * *", 60, true),
                new JobOpsApi.JobRegistration("demo.purge", "0 0 4 * * *", 86400, false),
                new JobOpsApi.JobRegistration("demo.old", "0 0 4 * * *", 86400, true)));
        // 下一次 worker 启动不再有 demo.old：不展示、不能执行
        jobs.register(List.of(
                new JobOpsApi.JobRegistration("demo.safe", "0 * * * * *", 60, true),
                new JobOpsApi.JobRegistration("demo.purge", "0 0 4 * * *", 86400, false)));
        Instant now = Instant.now();
        jobs.recordFinished(new JobOpsApi.JobFinished("demo.safe", now.minusSeconds(2), now, true, null, false));
        jobs.recordFinished(new JobOpsApi.JobFinished(
                "demo.safe", now.minusSeconds(1), now, false, "java.lang.IllegalStateException", false));

        JsonNode list = body(admin.get("/api/admin/v1/system/jobs"));
        assertThat(names(list)).containsExactlyInAnyOrder("demo.safe", "demo.purge");
        JsonNode safe = find(list, "job", "demo.safe");
        assertThat(safe.get("successToday").asInt()).isEqualTo(1);
        assertThat(safe.get("failureToday").asInt()).isEqualTo(1);
        assertThat(safe.get("consecutiveFailures").asInt()).isEqualTo(1);
        assertThat(safe.get("lastResult").asString()).isEqualTo("FAILED");
        assertThat(safe.get("lastError").asString()).isEqualTo("java.lang.IllegalStateException");
        assertThat(safe.get("overdue").asBoolean()).isFalse();
        // 失败的调度留一条运行记录，成功的不留
        JsonNode failed = body(admin.get("/api/admin/v1/system/jobs/runs?job=demo.safe"));
        assertThat(failed.get("total").asLong()).isEqualTo(1);
        assertThat(failed.get("items").get(0).get("triggerType").asString()).isEqualTo("SCHEDULED");

        // 从未成功：从开始跟踪算起超过 3 个周期判超期（超期的排最前）
        jdbc.sql("UPDATE job_status SET registered_at = ? WHERE job = 'demo.purge'")
                .param(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusDays(4))
                .update();
        JsonNode reordered = body(admin.get("/api/admin/v1/system/jobs"));
        assertThat(reordered.get(0).get("job").asString()).isEqualTo("demo.purge");
        assertThat(reordered.get(0).get("overdue").asBoolean()).isTrue();

        assertThat(new Browser().get("/api/admin/v1/system/jobs").statusCode()).isEqualTo(401);
        assertThat(code(admin.post("/api/admin/v1/system/jobs/demo.purge/run", "{}")))
                .isEqualTo("CONFIG_JOB_MANUAL_FORBIDDEN");
        assertThat(code(admin.post("/api/admin/v1/system/jobs/demo.old/run", "{}")))
                .isEqualTo("CONFIG_JOB_NOT_FOUND");
        assertThat(code(admin.post("/api/admin/v1/system/jobs/nope/run", "{}"))).isEqualTo("CONFIG_JOB_NOT_FOUND");

        HttpResponse<String> run = admin.post("/api/admin/v1/system/jobs/demo.safe/run", "{\"reason\":\"backfill\"}");
        assertThat(run.statusCode()).as(run.body()).isEqualTo(202);
        long runId = Long.parseLong(body(run).get("runId").asString());
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'system:job:run' AND target_id = 'demo.safe'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        // 同一任务不排第二个
        HttpResponse<String> second = admin.post("/api/admin/v1/system/jobs/demo.safe/run", "{}");
        assertThat(second.statusCode()).isEqualTo(409);
        assertThat(code(second)).isEqualTo("CONFIG_JOB_RUN_CONFLICT");

        assertThat(jobs.pendingRuns(5)).extracting(JobOpsApi.PendingJobRun::id).contains(runId);
        assertThat(jobs.claimRun(runId)).isTrue();
        assertThat(jobs.claimRun(runId)).as("只能认领一次").isFalse();
        assertThat(admin.post("/api/admin/v1/system/jobs/demo.safe/run", "{}").statusCode())
                .isEqualTo(409);
        jobs.finishRun(runId, "SUCCEEDED", null);
        JsonNode runs = body(admin.get("/api/admin/v1/system/jobs/runs?job=demo.safe"));
        JsonNode manual = find(runs.get("items"), "id", String.valueOf(runId));
        assertThat(manual.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(manual.get("reason").asString()).isEqualTo("backfill");
        assertThat(manual.get("durationMs").asLong()).isGreaterThanOrEqualTo(0);

        // 没有 worker 认领：过期，不再执行；崩溃遗留的 RUNNING 转失败；都不再挡新的手动执行
        long pending = Long.parseLong(body(admin.post("/api/admin/v1/system/jobs/demo.safe/run", "{}"))
                .get("runId")
                .asString());
        jdbc.sql("UPDATE job_run SET requested_at = ? WHERE id = ?")
                .params(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(11), pending)
                .update();
        assertThat(jobs.expireStaleRuns()).isEqualTo(1);
        assertThat(jobs.claimRun(pending)).isFalse();
        long lost = Long.parseLong(body(admin.post("/api/admin/v1/system/jobs/demo.safe/run", "{}"))
                .get("runId")
                .asString());
        assertThat(jobs.claimRun(lost)).isTrue();
        jdbc.sql("UPDATE job_run SET started_at = ? WHERE id = ?")
                .params(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusHours(7), lost)
                .update();
        assertThat(jobs.expireStaleRuns()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT error FROM job_run WHERE id = ?")
                        .param(lost)
                        .query(String.class)
                        .single())
                .isEqualTo("WORKER_LOST");
        assertThat(admin.post("/api/admin/v1/system/jobs/demo.safe/run", "{}").statusCode())
                .isEqualTo(202);

        // 90 天清理只删已结束的
        assertThat(jobs.purgeRuns(Instant.now().plusSeconds(60))).isGreaterThan(0);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM job_run WHERE status = 'PENDING'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- 帮助中心

    @Test
    @Order(2)
    void helpCenterVersionedPublishing() throws Exception {
        Browser buyer = new Browser();
        HttpResponse<String> seeded = buyer.get("/api/buyer/v1/help/articles");
        assertThat(seeded.statusCode()).isEqualTo(200);
        assertThat(seeded.headers().firstValue("Cache-Control").orElse("")).contains("max-age=60");
        assertThat(seeded.headers().firstValue("Set-Cookie"))
                .as("可缓存响应不带 Set-Cookie")
                .isEmpty();
        assertThat(names(body(seeded), "slug")).contains("track-your-order", "return-an-item");
        assertThat(body(buyer.get("/api/buyer/v1/help/articles/return-an-item"))
                        .get("body")
                        .asString())
                .contains("/policies/returns");
        assertThat(code(buyer.get("/api/buyer/v1/help/articles/no-such-page"))).isEqualTo("CMS_PAGE_NOT_FOUND");
        assertThat(buyer.get("/api/buyer/v1/help/articles/..%2Fetc").statusCode())
                .isGreaterThanOrEqualTo(400);

        assertThat(code(admin.post(
                        "/api/admin/v1/cms/pages", "{\"slug\":\"Bad Slug\",\"title\":\"x\",\"body\":\"y\"}")))
                .isEqualTo("CMS_PAGE_INVALID");
        HttpResponse<String> created = admin.post(
                "/api/admin/v1/cms/pages",
                "{\"slug\":\"gift-cards\",\"title\":\"Gift cards\",\"category\":\"Payments\",\"sortOrder\":5,"
                        + "\"body\":\"First version\",\"changeSummary\":\"new\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode page = body(created).get("page");
        String id = page.get("id").asString();
        assertThat(page.get("status").asString()).isEqualTo("DRAFT");
        assertThat(page.get("draftVersionNo").asInt()).isEqualTo(1);
        assertThat(code(admin.post(
                        "/api/admin/v1/cms/pages", "{\"slug\":\"gift-cards\",\"title\":\"Dup\",\"body\":\"y\"}")))
                .isEqualTo("CMS_PAGE_SLUG_TAKEN");
        // 未发布：买家不可见
        assertThat(buyer.get("/api/buyer/v1/help/articles/gift-cards").statusCode())
                .isEqualTo(404);

        int version = page.get("version").asInt();
        HttpResponse<String> stale =
                admin.post("/api/admin/v1/cms/pages/" + id + "/publish", "{\"version\":" + (version + 5) + "}");
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(code(stale)).isEqualTo("CMS_PAGE_VERSION_CONFLICT");
        JsonNode published =
                body(admin.post("/api/admin/v1/cms/pages/" + id + "/publish", "{\"version\":" + version + "}"));
        assertThat(published.get("page").get("liveVersionNo").asInt()).isEqualTo(1);
        assertThat(published.get("page").get("draftVersionNo").isNull()).isTrue();
        version = published.get("page").get("version").asInt();
        JsonNode live = body(buyer.get("/api/buyer/v1/help/articles/gift-cards"));
        assertThat(live.get("body").asString()).isEqualTo("First version");
        assertThat(live.get("versionNo").asInt()).isEqualTo(1);
        assertThat(code(admin.post("/api/admin/v1/cms/pages/" + id + "/publish", "{\"version\":" + version + "}")))
                .isEqualTo("CMS_PAGE_NO_DRAFT");

        // 改动一律新建版本：草稿不影响买家，已发布版本正文不变
        JsonNode draft = body(admin.send(
                "PUT",
                "/api/admin/v1/cms/pages/" + id + "/draft",
                "{\"title\":\"Gift cards v2\",\"body\":\"Second version\",\"version\":" + version + "}"));
        assertThat(draft.get("page").get("draftVersionNo").asInt()).isEqualTo(2);
        assertThat(draft.get("versions")).hasSize(2);
        assertThat(body(buyer.get("/api/buyer/v1/help/articles/gift-cards"))
                        .get("body")
                        .asString())
                .isEqualTo("First version");

        // 定时发布：到点前买家仍看上一版（读时判定）
        version = draft.get("page").get("version").asInt();
        Instant future = Instant.now().plus(Duration.ofDays(1));
        JsonNode scheduled = body(admin.post(
                "/api/admin/v1/cms/pages/" + id + "/publish",
                "{\"effectiveAt\":\"" + future + "\",\"version\":" + version + "}"));
        assertThat(scheduled.get("page").get("liveVersionNo").asInt()).isEqualTo(1);
        assertThat(scheduled.get("page").get("scheduledAt").isNull()).isFalse();
        assertThat(body(buyer.get("/api/buyer/v1/help/articles/gift-cards"))
                        .get("versionNo")
                        .asInt())
                .isEqualTo(1);
        jdbc.sql("UPDATE cms_page_version SET effective_at = ? WHERE page_id = ? AND version_no = 2")
                .params(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusSeconds(1), Long.parseLong(id))
                .update();
        JsonNode due = body(buyer.get("/api/buyer/v1/help/articles/gift-cards"));
        assertThat(due.get("versionNo").asInt()).isEqualTo(2);
        assertThat(due.get("title").asString()).isEqualTo("Gift cards v2");
        assertThat(jdbc.sql("SELECT body FROM cms_page_version WHERE page_id = ? AND version_no = 1")
                        .param(Long.parseLong(id))
                        .query(String.class)
                        .single())
                .isEqualTo("First version");

        // 下线：买家 404、目录不含；恢复后回到已发布
        version = scheduled.get("page").get("version").asInt();
        JsonNode archived = body(admin.post(
                "/api/admin/v1/cms/pages/" + id + "/archive", "{\"archived\":true,\"version\":" + version + "}"));
        assertThat(archived.get("page").get("status").asString()).isEqualTo("ARCHIVED");
        assertThat(buyer.get("/api/buyer/v1/help/articles/gift-cards").statusCode())
                .isEqualTo(404);
        assertThat(names(body(buyer.get("/api/buyer/v1/help/articles")), "slug"))
                .doesNotContain("gift-cards");
        JsonNode restored = body(admin.post(
                "/api/admin/v1/cms/pages/" + id + "/archive",
                "{\"archived\":false,\"version\":"
                        + archived.get("page").get("version").asInt() + "}"));
        assertThat(restored.get("page").get("status").asString()).isEqualTo("PUBLISHED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'cms:page:publish' AND target_id = ?")
                        .param(id)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    // ---------------------------------------------------------------- 通知模板与映射

    @Test
    @Order(3)
    void notificationTemplateVersionsAndMappings() throws Exception {
        JsonNode list = body(admin.get("/api/admin/v1/notification/templates"));
        JsonNode otp = findWhere(list, "templateCode", "AUTH_OTP", "channel", "EMAIL");
        assertThat(otp.get("activeVersion").asInt()).isEqualTo(1);
        JsonNode detail = body(admin.get("/api/admin/v1/notification/templates/AUTH_OTP/EMAIL"));
        List<String> vars = new ArrayList<>();
        detail.get("variables").forEach(v -> vars.add(v.asString()));
        assertThat(vars).isNotEmpty();
        String var = vars.get(0);

        // 变量只能用已有的
        HttpResponse<String> unknown = admin.send(
                "PUT",
                "/api/admin/v1/notification/templates/AUTH_OTP/EMAIL/draft",
                "{\"subject\":\"Your code\",\"body\":\"{{notAVariable}}\"}");
        assertThat(code(unknown)).isEqualTo("NOTIFY_TEMPLATE_INVALID");
        assertThat(body(unknown).get("message").asString()).contains("notAVariable");
        assertThat(code(admin.get("/api/admin/v1/notification/templates/NOPE/EMAIL")))
                .isEqualTo("NOTIFY_TEMPLATE_UNKNOWN");

        String newBody = "Updated copy {{" + var + "}}";
        JsonNode draft = body(admin.send(
                "PUT",
                "/api/admin/v1/notification/templates/AUTH_OTP/EMAIL/draft",
                "{\"subject\":\"Your new code\",\"body\":\"" + newBody + "\"}"));
        JsonNode v2 = draft.get("versions").get(0);
        assertThat(v2.get("status").asString()).isEqualTo("DRAFT");
        assertThat(v2.get("version").asInt()).isEqualTo(2);

        // 草稿不影响发送
        String to = "tpl@example.test";
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "U3-TPL-1", "AUTH_OTP", "EMAIL", "BUYER", 1L, to, Map.of(var, "VALUE1")));
        assertThat(last(to).subject()).isNotEqualTo("Your new code");

        // 改过的草稿：拿旧时间戳发布被拒（防止发布没看过的内容）
        String stamp = v2.get("updatedAt").asString();
        Thread.sleep(5);
        JsonNode edited = body(admin.send(
                "PUT",
                "/api/admin/v1/notification/templates/AUTH_OTP/EMAIL/draft",
                "{\"subject\":\"Your new code\",\"body\":\"" + newBody + "\",\"expectedDraftUpdatedAt\":\"" + stamp
                        + "\"}"));
        HttpResponse<String> stalePublish = admin.post(
                "/api/admin/v1/notification/templates/AUTH_OTP/EMAIL/publish",
                "{\"draftVersion\":2,\"expectedDraftUpdatedAt\":\"" + stamp + "\"}");
        assertThat(stalePublish.statusCode()).as(stalePublish.body()).isEqualTo(409);

        String current = edited.get("versions").get(0).get("updatedAt").asString();
        JsonNode preview = body(admin.post(
                "/api/admin/v1/notification/templates/AUTH_OTP/EMAIL/preview",
                "{\"subject\":\"Your new code\",\"body\":\"" + newBody + "\"}"));
        assertThat(preview.get("body").asString()).isEqualTo("Updated copy [" + var + "]");

        JsonNode published = body(admin.post(
                "/api/admin/v1/notification/templates/AUTH_OTP/EMAIL/publish",
                "{\"draftVersion\":2,\"expectedDraftUpdatedAt\":\"" + current + "\"}"));
        assertThat(published.get("versions").get(0).get("status").asString()).isEqualTo("ACTIVE");
        assertThat(published.get("versions").get(1).get("status").asString()).isEqualTo("RETIRED");
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "U3-TPL-2", "AUTH_OTP", "EMAIL", "BUYER", 1L, to, Map.of(var, "VALUE2")));
        assertThat(last(to).subject()).isEqualTo("Your new code");
        assertThat(last(to).textBody()).isEqualTo("Updated copy VALUE2");

        // 营销页脚不能去掉退订链接与地址（CAN-SPAM）
        assertThat(code(admin.send(
                        "PUT",
                        "/api/admin/v1/notification/templates/MARKETING_EMAIL_FOOTER/EMAIL/draft",
                        "{\"body\":\"Bye {{companyName}}\"}")))
                .isEqualTo("NOTIFY_TEMPLATE_INVALID");

        // 映射：取消 EMAIL 渠道邮件监听器不再取到；无模板的渠道拒绝；并发冲突
        JsonNode mappings = body(admin.get("/api/admin/v1/notification/mappings"));
        JsonNode m = find(mappings, "templateCode", "PRICE_APPROVAL_REQUESTED");
        String mid = m.get("id").asString();
        int mv = m.get("version").asInt();
        assertThat(code(admin.send(
                        "PUT",
                        "/api/admin/v1/notification/mappings/" + mid,
                        "{\"enabled\":true,\"channels\":[\"SMS\"],\"version\":" + mv + "}")))
                .isEqualTo("NOTIFY_TEMPLATE_INVALID");
        JsonNode off = body(admin.send(
                "PUT",
                "/api/admin/v1/notification/mappings/" + mid,
                "{\"enabled\":false,\"channels\":[\"EMAIL\"],\"version\":" + mv + "}"));
        assertThat(off.get("enabled").asBoolean()).isFalse();
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/notification/mappings/" + mid,
                                "{\"enabled\":true,\"channels\":[\"EMAIL\"],\"version\":" + mv + "}")
                        .statusCode())
                .isEqualTo(409);

        // 合规必发的映射：不可停用、不可去掉已有渠道；页面据 required 置灰
        JsonNode confirmed =
                find(body(admin.get("/api/admin/v1/notification/mappings")), "templateCode", "ORDER_CONFIRMED");
        assertThat(confirmed.get("required").asBoolean()).isTrue();
        assertThat(code(admin.send(
                        "PUT",
                        "/api/admin/v1/notification/mappings/"
                                + confirmed.get("id").asString(),
                        "{\"enabled\":false,\"channels\":[\"EMAIL\",\"INBOX\"],\"version\":"
                                + confirmed.get("version").asInt() + "}")))
                .isEqualTo("NOTIFY_TEMPLATE_INVALID");
        HttpResponse<String> dropped = admin.send(
                "PUT",
                "/api/admin/v1/notification/mappings/" + confirmed.get("id").asString(),
                "{\"enabled\":true,\"channels\":[\"INBOX\"],\"version\":"
                        + confirmed.get("version").asInt() + "}");
        assertThat(dropped.statusCode()).as(dropped.body()).isEqualTo(400);
        assertThat(body(dropped).get("message").asString()).contains("ORDER_CONFIRMED");

        // 映射关闭：改价待审批不发信；打开后发
        publishPriceApproval(990001L);
        Thread.sleep(500);
        assertThat(mail.sent.stream().filter(s -> s.to().equals("ops@example.test")))
                .isEmpty();
        admin.send(
                "PUT",
                "/api/admin/v1/notification/mappings/" + mid,
                "{\"enabled\":true,\"channels\":[\"EMAIL\"],\"version\":"
                        + off.get("version").asInt() + "}");
        publishPriceApproval(990002L);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> mail.sent.stream().anyMatch(s -> s.to().equals("ops@example.test")));
        OutboundMessage ops = last("ops@example.test");
        assertThat(ops.subject()).contains("990002");
        assertThat(ops.textBody()).contains("DROP_OVER_LIMIT").contains("/prices");
    }

    private void publishPriceApproval(long changeRequestId) {
        tx.executeWithoutResult(s -> events.publishEvent(new PriceApprovalRequested(
                DomainEvent.newEventId(),
                String.valueOf(changeRequestId),
                Instant.now(),
                changeRequestId,
                1L,
                changeRequestId,
                List.of("DROP_OVER_LIMIT"))));
    }

    // ---------------------------------------------------------------- 流程查看、MSRP、税务、发品指标

    @Test
    @Order(4)
    void flowViewIsReadOnlyAndUsesTheBuiltinFlow() throws Exception {
        JsonNode flows = body(admin.get("/api/admin/v1/system/flows"));
        assertThat(names(flows, "orderFlowType"))
                .containsExactly(
                        "PHYSICAL_PLATFORM", "PHYSICAL_SELLER", "PHYSICAL_WITH_INSTALL", "VOUCHER", "CREDENTIAL");
        JsonNode waitPay = find(flows.get(0).get("stages"), "code", "WAIT_PAY");
        assertThat(find(waitPay.get("timeouts"), "configKey", "trade.pay-timeout")
                        .get("currentValue")
                        .asString())
                .isNotBlank();
    }

    @Test
    @Order(5)
    void pendingMsrpQueueListsOnlyUnverifiedSubmissions() throws Exception {
        jdbc.sql("""
                INSERT INTO offer_price (id, offer_id, product_id, seller_id, price_type, amount, currency, evidence_ref,
                  msrp_verify_status, status, version, created_by, created_at, updated_at, start_at)
                VALUES (?, 71, 72, 1, 'MSRP', 99.00, 'USD', ?, ?, 'SCHEDULED', 0, 5, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                .params(470501L, "https://example.test/list.pdf", "PENDING")
                .update();
        jdbc.sql("""
                INSERT INTO offer_price (id, offer_id, product_id, seller_id, price_type, amount, currency, evidence_ref,
                  msrp_verify_status, status, version, created_by, created_at, updated_at, start_at)
                VALUES (?, 73, 74, 1, 'MSRP', 80.00, 'USD', ?, ?, 'ACTIVE', 0, 5, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").params(470502L, "https://example.test/ok.pdf", "VERIFIED").update();
        JsonNode page = body(admin.get("/api/admin/v1/prices/msrp/pending"));
        assertThat(page.get("total").asLong()).isEqualTo(1);
        JsonNode item = page.get("items").get(0);
        assertThat(item.get("priceId").asString()).isEqualTo("470501");
        assertThat(item.get("amount").get("amount").asString()).isEqualTo("99.00");
    }

    @Test
    @Order(6)
    void taxConfigValidatesStructureAuditsAndNexusMonitorCounts() throws Exception {
        JsonNode settings = body(admin.get("/api/admin/v1/tax/settings"));
        JsonNode registered = find(settings.get("settings"), "key", "tax.registered-states");
        assertThat(registered.get("value").asString()).isEqualTo("[]");
        assertThat(code(admin.send(
                        "PUT",
                        "/api/admin/v1/tax/settings/tax.registered-states",
                        "{\"value\":\"[{\\\"state\\\":\\\"new jersey\\\"}]\",\"version\":0}")))
                .isEqualTo("CONFIG_VALUE_INVALID");
        assertThat(code(admin.send(
                        "PUT", "/api/admin/v1/tax/settings/trade.pay-timeout", "{\"value\":\"PT1M\",\"version\":0}")))
                .isEqualTo("CONFIG_KEY_NOT_FOUND");
        HttpResponse<String> ok = admin.send(
                "PUT",
                "/api/admin/v1/tax/settings/tax.registered-states",
                "{\"value\":\"[{\\\"state\\\":\\\"NJ\\\",\\\"effectiveDate\\\":\\\"2026-01-01\\\"}]\",\"version\":"
                        + registered.get("version").asInt() + ",\"reason\":\"registered\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'tax:config:update' AND target_id = 'tax.registered-states'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        int stripeVersion = settings.get("stripeVersion").asInt();
        JsonNode on = body(
                admin.send("PUT", "/api/admin/v1/tax/stripe", "{\"enabled\":true,\"version\":" + stripeVersion + "}"));
        assertThat(on.get("stripeEnabled").asBoolean()).isTrue();
        body(admin.send(
                "PUT",
                "/api/admin/v1/tax/stripe",
                "{\"enabled\":false,\"version\":" + on.get("stripeVersion").asInt() + "}"));
    }

    @Test
    @Order(7)
    void nexusMonitorRuns() throws Exception {
        JsonNode nexus = body(admin.get("/api/admin/v1/tax/nexus"));
        assertThat(nexus.get("rows").isArray()).isTrue();
        assertThat(nexus.get("from").asString()).isNotBlank();
    }

    @Test
    @Order(8)
    void listingMetricsAggregateByChannelAndRule() throws Exception {
        String issues =
                "[{\"code\":\"PROHIBITED_WORD\",\"severity\":\"ERROR\"},{\"code\":\"PROHIBITED_WORD\",\"severity\":\"ERROR\"}]";
        jdbc.sql("""
                INSERT INTO listing_submission (id, submission_no, seller_id, external_ref, revision, spec_version,
                  category_spec_etag, category_id, content_key, content, content_sha256, status, issues, error_count,
                  client_type, client_id, created_at, updated_at, reviewed_at)
                VALUES (470601, 'LSU3A', 1, 'u3-a', 1, 'listing-md/v1', '', 0, 'db:a', 'x', REPEAT('0', 64), 'VALIDATION_FAILED',
                  CAST(? AS JSON), 2, 'API', 'k', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), NULL)""").param(issues).update();
        jdbc.sql("""
                INSERT INTO listing_submission (id, submission_no, seller_id, external_ref, revision, spec_version,
                  category_spec_etag, category_id, content_key, content, content_sha256, status, issues, error_count,
                  client_type, client_id, created_at, updated_at, reviewed_at)
                VALUES (470602, 'LSU3B', 1, 'u3-b', 1, 'listing-md/v1', '', 0, 'db:b', 'x', REPEAT('0', 64), 'PUBLISHED',
                  NULL, 0, 'API', 'k', UTC_TIMESTAMP(3) - INTERVAL 60 MINUTE, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").update();
        JsonNode m = body(admin.get("/api/admin/v1/listing/metrics?days=7"));
        JsonNode api = find(m.get("channels"), "clientType", "API");
        assertThat(api.get("total").asString()).isEqualTo("2");
        assertThat(api.get("validationFailed").asString()).isEqualTo("1");
        assertThat(api.get("approved").asString()).isEqualTo("1");
        assertThat(api.get("passRate").asDouble()).isEqualTo(1.0);
        assertThat(api.get("avgReviewMinutes").asLong()).isEqualTo(60);
        assertThat(find(m.get("topIssues"), "code", "PROHIBITED_WORD")
                        .get("hits")
                        .asString())
                .isEqualTo("2");
    }

    // ---------------------------------------------------------------- 工具

    private OutboundMessage last(String to) {
        for (int i = mail.sent.size() - 1; i >= 0; i--) {
            if (mail.sent.get(i).to().equals(to)) {
                return mail.sent.get(i);
            }
        }
        throw new AssertionError("no email to " + to);
    }

    private JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    private String code(HttpResponse<String> r) {
        return body(r).path("code").asString("");
    }

    private static List<String> names(JsonNode list) {
        return names(list, "job");
    }

    private static List<String> names(JsonNode list, String field) {
        List<String> out = new ArrayList<>();
        list.forEach(n -> out.add(n.get(field).asString()));
        return out;
    }

    private static JsonNode find(JsonNode list, String field, String value) {
        for (JsonNode n : list) {
            if (value.equals(n.path(field).asString(""))) {
                return n;
            }
        }
        throw new AssertionError("no " + field + " = " + value + " in " + list);
    }

    private static JsonNode findWhere(JsonNode list, String f1, String v1, String f2, String v2) {
        for (JsonNode n : list) {
            if (v1.equals(n.path(f1).asString("")) && v2.equals(n.path(f2).asString(""))) {
                return n;
            }
        }
        throw new AssertionError("not found: " + v1 + " / " + v2);
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body);
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .method(method, HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
