package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.BuyerQuoteApi;
import com.yuanyuan.b2b.api.CompanyAdminApi;
import com.yuanyuan.channel.open.api.HumanVerificationApi;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.user.api.RiskAdminApi.AddBlockCommand;
import com.yuanyuan.user.api.RiskApi.BlockType;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B2B 步 2 T6：站点买家接口（真实 HTTP、MySQL、Redis、Mailpit）——询盘、附件、邮件链接登录、账户、开关、限频、人机验证与风控。
 * 人机验证在本类里一直开着（令牌一次性）；每次提交用新的 IP 与邮箱，避免撞风控的频率规则。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.edge-keys=" + B2bBuyerHttpIntegrationTest.EDGE,
            "shop.b2b.allowed-origins=" + B2bBuyerHttpIntegrationTest.SITE,
            "shop.b2b.site-url=" + B2bBuyerHttpIntegrationTest.SITE
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bBuyerHttpIntegrationTest {

    static final String EDGE = "edge-a-edge-a-edge-a-edge-a-edge-a";
    static final String SITE = "https://site.example.test";
    static final String API = "/api/b2b/v1";
    static final Duration WAIT = Duration.ofSeconds(30);
    static final Pattern LINK = Pattern.compile("https://site\\.example\\.test(/zh)?/account#t=([A-Za-z0-9_-]{43})");

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry r) {
        MAILPIT.start();
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        @Primary
        MemoryStorage memoryStorage() {
            return new MemoryStorage();
        }

        @Bean
        @Primary
        OneTimeHuman human() {
            return new OneTimeHuman();
        }

        @Bean
        @Primary
        Quotes quotes() {
            return new Quotes();
        }
    }

    static void hold(CountDownLatch gate) {
        try {
            if (!gate.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("gate not opened");
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static class MemoryStorage implements ObjectStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final AtomicInteger waiting = new AtomicInteger();
        /** 非空时写入卡住，直到打开。 */
        volatile CountDownLatch gate;

        @Override
        public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
            return new PresignedPut("https://storage.example.test/" + key, Instant.now());
        }

        @Override
        public void put(String key, String contentType, byte[] content) {
            CountDownLatch g = gate;
            if (g != null) {
                waiting.incrementAndGet();
                hold(g);
            }
            objects.put(key, content);
        }

        @Override
        public String publicUrl(String key) {
            return "https://storage.example.test/" + key;
        }

        @Override
        public Optional<byte[]> get(String key, long maxBytes) {
            return Optional.ofNullable(objects.get(key));
        }

        @Override
        public void delete(String key) {
            objects.remove(key);
        }
    }

    /** 人机验证：{@code ok-} 开头的令牌第一次通过，再用就失败（同 Turnstile）。 */
    static class OneTimeHuman implements HumanVerificationApi {
        final Set<String> used = ConcurrentHashMap.newKeySet();
        final AtomicInteger waiting = new AtomicInteger();
        /** {@code ok-slow-} 开头的令牌卡住，直到打开。 */
        volatile CountDownLatch gate = new CountDownLatch(0);

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public String provider() {
            return TURNSTILE;
        }

        @Override
        public String siteKey() {
            return "site-key-under-test";
        }

        @Override
        public Verification verify(String token, String remoteIp) {
            if (token != null && token.startsWith("ok-slow-")) {
                waiting.incrementAndGet();
                hold(gate);
            }
            return token != null && token.startsWith("ok-") && used.add(token)
                    ? new Verification(true, List.of())
                    : Verification.failed("invalid-input-response");
        }
    }

    /** 报价由 T7 实现，这里按接口约定给数据（联系人 + 询盘号 → 报价）。 */
    static class Quotes implements BuyerQuoteApi {
        final Map<String, List<BuyerQuote>> byInquiry = new ConcurrentHashMap<>();
        final Map<String, QuotePdf> pdfs = new ConcurrentHashMap<>();

        @Override
        public List<BuyerQuote> listForInquiry(long contactId, String inquiryNo) {
            return byInquiry.getOrDefault(contactId + "/" + inquiryNo, List.of());
        }

        @Override
        public Optional<QuotePdf> pdf(long contactId, String quoteNo) {
            return Optional.ofNullable(pdfs.get(contactId + "/" + quoteNo));
        }
    }

    @Autowired
    CompanyAdminApi companies;

    @Autowired
    PlatformTransactionManager txManager;

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    @Autowired
    Quotes quotes;

    @Autowired
    RiskAdminApi riskAdmin;

    @Autowired
    MemoryStorage storage;

    @Autowired
    OneTimeHuman human;

    @Autowired
    DataSource dataSource;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry meters;

    @Autowired
    FindByIndexNameSessionRepository<? extends Session> sessions;

    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void open() {
        flag("b2b.inquiry", true);
        flag("b2b.account", true);
    }

    // ---------------------------------------------------------------- 全流程

    @Test
    void inquiryToAccountAndBackOut() throws Exception {
        String slug = listing("Enamel pins", "珐琅徽章");
        Browser b = new Browser();
        JsonNode cfg = b.get("/config").json();
        assertThat(cfg.get("signedIn").asBoolean()).isFalse();
        assertThat(cfg.get("turnstileSiteKey").asString()).isEqualTo("site-key-under-test");

        Reply up = b.upload("drawing.pdf", pdf(), human());
        assertThat(up.status()).as(up.text()).isEqualTo(201);
        assertThat(up.json().get("fileName").asString()).isEqualTo("drawing.pdf");
        assertThat(up.json().get("size").asLong()).isEqualTo(pdf().length);

        String email = email();
        Map<String, Object> form = form(email);
        form.put("listingSlugs", List.of(slug));
        form.put("uploadTokens", List.of(up.json().get("uploadToken").asString()));
        form.put("utm", Map.of("source", "google", "unknown", "x"));
        Reply r = b.submit(key(), form);
        assertThat(r.status()).as(r.text()).isEqualTo(201);
        String no = r.json().get("inquiryNo").asString();
        assertThat(no).matches("IQ[0-9A-Z]{8,18}");
        assertThat(r.json().get("accountEnabled").asBoolean()).isTrue();
        assertThat(r.header("Cache-Control")).contains("no-store");
        assertThat(b.cookie("SHOP_B2B_SID")).as("提交询盘不建会话").isNull();
        assertThat(r.text()).doesNotContain(email);

        // 没登录看不到
        Reply anon = b.get("/me");
        assertThat(anon.status()).isEqualTo(401);
        assertThat(anon.json().get("code").asString()).isEqualTo("COMMON_UNAUTHENTICATED");

        // 登录：Cookie 属性、资料、退出
        String token = token(mailTo(email, no));
        Reply in = b.post("/auth/consume", Map.of("token", token));
        assertThat(in.status()).as(in.text()).isEqualTo(200);
        assertThat(in.json().get("displayName").asString()).isEqualTo("Jane Buyer");
        assertThat(in.setCookie("SHOP_B2B_SID"))
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Max-Age=7776000")
                .doesNotContain("Domain");
        assertThat(b.get("/config").json().get("signedIn").asBoolean()).isTrue();

        JsonNode me = b.get("/me").json();
        assertThat(me.get("email").asString()).isEqualTo(email);
        assertThat(me.get("company").asString()).isEqualTo("Acme Gifts");
        assertThat(me.get("phone").isNull()).isTrue();
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("displayName", "Jane B.");
        profile.put("phone", "+1 415 555 0100");
        profile.put("company", "Acme Gifts");
        profile.put("market", null);
        profile.put("language", "zh");
        profile.put("email", "evil@example.com");
        Reply put = b.put("/me", profile);
        assertThat(put.status()).as(put.text()).isEqualTo(200);
        me = b.get("/me").json();
        assertThat(me.get("displayName").asString()).isEqualTo("Jane B.");
        assertThat(me.get("email").asString()).as("邮箱不可改").isEqualTo(email);
        assertThat(me.get("market").isNull()).isTrue();
        profile.put("company", "");
        Reply bad = b.put("/me", profile);
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.json().get("details").get("field").asString()).isEqualTo("company");

        // 询盘列表按语言给标题
        JsonNode list = b.get("/me/inquiries?page=1&size=20").json();
        assertThat(list.get("total").asLong()).isEqualTo(1);
        JsonNode row = list.get("items").get(0);
        assertThat(row.get("inquiryNo").asString()).isEqualTo(no);
        assertThat(row.get("status").asString()).isEqualTo("RECEIVED");
        assertThat(row.get("hasQuote").asBoolean()).isFalse();
        assertThat(row.get("itemTitles").get(0).asString()).isEqualTo("Enamel pins");
        assertThat(Instant.parse(row.get("createdAt").asString()))
                .isBefore(Instant.now().plusSeconds(5));
        assertThat(b.zh().get("/me/inquiries")
                        .json()
                        .get("items")
                        .get(0)
                        .get("itemTitles")
                        .get(0)
                        .asString())
                .isEqualTo("珐琅徽章");
        assertThat(b.get("/me/inquiries?page=2").json().get("items").size()).isZero();
        assertThat(b.get("/me/inquiries?page=0").status()).isEqualTo(400);
        assertThat(b.get("/me/inquiries?size=x").status()).isEqualTo(400);

        JsonNode d = b.get("/me/inquiries/" + no).json();
        assertThat(d.get("message").asString()).isEqualTo("Need samples first.");
        assertThat(d.get("items").get(0).get("slug").asString()).isEqualTo(slug);
        assertThat(d.get("items").get(0).get("title").get("zh").asString()).isEqualTo("珐琅徽章");
        assertThat(d.get("attachments").get(0).get("fileName").asString()).isEqualTo("drawing.pdf");
        assertThat(d.get("quotes").size()).isZero();
        assertThat(d.get("chatSessionId").isNull()).isTrue();

        Reply out = b.post("/auth/logout", null);
        assertThat(out.status()).isEqualTo(204);
        assertThat(out.setCookie("SHOP_B2B_SID")).contains("Max-Age=0");
        assertThat(b.get("/me").status()).isEqualTo(401);
        assertThat(b.get("/config").json().get("signedIn").asBoolean()).isFalse();
        assertThat(b.post("/auth/logout", null).status()).as("重复退出").isEqualTo(204);
        Reply again = b.zh().post("/auth/consume", Map.of("token", token));
        assertThat(again.status()).isEqualTo(400);
        assertThat(again.json().get("code").asString()).isEqualTo("B2B_LINK_INVALID");
        assertThat(again.json().get("message").asString()).isEqualTo("链接已失效，请重新获取。");
        assertThat(jdbc.sql("SELECT utm FROM b2b_inquiry WHERE inquiry_no = ?")
                        .param(no)
                        .query(String.class)
                        .single())
                .contains("google")
                .doesNotContain("unknown");
    }

    @Test
    void quotesAreShownAndDownloadedOnlyByTheirContact() throws Exception {
        Buyer a = signedIn();
        Buyer other = signedIn();
        String quoteNo = "QT" + uid().toUpperCase(java.util.Locale.ROOT);
        quotes.byInquiry.put(
                a.contactId() + "/" + a.inquiryNo(),
                List.of(
                        new BuyerQuoteApi.BuyerQuote(
                                quoteNo,
                                2,
                                Money.usd("1234567.5"),
                                Instant.parse("2026-11-21T10:00:00Z"),
                                LocalDate.of(2026, 12, 21)),
                        new BuyerQuoteApi.BuyerQuote(
                                quoteNo + "X", 1, Money.usd("1"), Instant.parse("2026-11-20T10:00:00Z"), null)));
        quotes.pdfs.put(
                a.contactId() + "/" + quoteNo,
                new BuyerQuoteApi.QuotePdf("报价 " + quoteNo + "-v2.pdf", "%PDF-quote".getBytes(StandardCharsets.UTF_8)));

        JsonNode q = a.browser().get("/me/inquiries/" + a.inquiryNo()).json().get("quotes");
        assertThat(q.get(0).get("total").isString()).isTrue();
        assertThat(q.get(0).get("total").asString()).isEqualTo("1234567.50");
        assertThat(q.get(0).get("currency").asString()).isEqualTo("USD");
        assertThat(q.get(0).get("version").asInt()).isEqualTo(2);
        assertThat(q.get(0).get("sentAt").asString()).isEqualTo("2026-11-21T10:00:00Z");
        assertThat(q.get(0).get("validUntil").asString()).isEqualTo("2026-12-21");
        assertThat(q.get(1).get("validUntil").isNull()).isTrue();
        String pdfUrl = q.get(0).get("pdfUrl").asString();
        assertThat(pdfUrl).isEqualTo(API + "/me/quotes/" + quoteNo + "/pdf");

        String path = pdfUrl.substring(API.length());
        Reply ok = a.browser().get(path, "Accept", "application/pdf, application/json");
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.header("Content-Type")).startsWith("application/pdf");
        assertThat(ok.header("Content-Disposition")).startsWith("attachment");
        assertThat(ok.header("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(ok.header("Cache-Control")).contains("no-store");
        assertThat(ok.text()).isEqualTo("%PDF-quote");

        // 别人的、不存在的：同样的 404，且错误体是 JSON（即使只接受 PDF）
        for (String accept : List.of("application/pdf, application/json", "application/pdf")) {
            Reply no = other.browser().get(path, "Accept", accept);
            Reply none = other.browser().get("/me/quotes/QTNONE1234/pdf", "Accept", accept);
            for (Reply r : List.of(no, none)) {
                assertThat(r.status()).isEqualTo(404);
                assertThat(r.header("Content-Type")).startsWith("application/json");
                assertThat(r.json().get("code").asString()).isEqualTo("B2B_NOT_FOUND");
            }
            assertThat(no.json().get("message")).isEqualTo(none.json().get("message"));
        }
        assertThat(new Browser().get(path, "Accept", "application/pdf").status())
                .isEqualTo(401);
        // 别人的询盘与不存在的询盘分不出来
        Reply foreign = other.browser().get("/me/inquiries/" + a.inquiryNo());
        Reply missing = other.browser().get("/me/inquiries/IQNONE12345");
        assertThat(foreign.status()).isEqualTo(404);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(foreign.json().get("code")).isEqualTo(missing.json().get("code"));
        assertThat(foreign.json().get("message")).isEqualTo(missing.json().get("message"));
        assertThat(other.browser().get("/me/inquiries").json().get("total").asLong())
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- 会话

    @Test
    void signingInReplacesTheOldSessionAndItsAttributes() throws Exception {
        Buyer a = signedIn();
        String oldCookie = a.browser().cookie("SHOP_B2B_SID");
        String oldId = new String(Base64.getDecoder().decode(oldCookie), StandardCharsets.UTF_8);
        plant(sessions, oldId, "leftover", "from-a");

        // 令牌无效：现有会话不动
        assertThat(a.browser()
                        .post("/auth/consume", Map.of("token", "x".repeat(43)))
                        .status())
                .isEqualTo(400);
        assertThat(a.browser().get("/me").status()).isEqualTo(200);

        Submitted second = submitted(new Browser());
        Reply in = a.browser().post("/auth/consume", Map.of("token", token(mailTo(second.email(), second.no()))));
        assertThat(in.status()).isEqualTo(200);
        String newCookie = a.browser().cookie("SHOP_B2B_SID");
        assertThat(newCookie).isNotEqualTo(oldCookie);
        assertThat(a.browser().get("/me").json().get("email").asString()).isEqualTo(second.email());
        assertThat(sessions.findById(oldId)).isNull();
        Browser thief = new Browser();
        thief.cookies.put("SHOP_B2B_SID", oldCookie);
        assertThat(thief.get("/me").status()).isEqualTo(401);

        Session now = sessions.findById(new String(Base64.getDecoder().decode(newCookie), StandardCharsets.UTF_8));
        assertThat(now.<Object>getAttribute("leftover")).isNull();
        assertThat(now.getMaxInactiveInterval()).isEqualTo(Duration.ofDays(30));
        SessionPrincipal p = now.getAttribute(Auth.PRINCIPAL_ATTR);
        assertThat(p.accountType()).isEqualTo(SessionPrincipal.B2B_CONTACT);
        assertThat(Duration.between(p.authenticatedAt(), p.absoluteExpiresAt())).isEqualTo(Duration.ofDays(90));
        assertThat(p.displayName()).as("会话里不放个人信息").isNull();
    }

    @Test
    void anonymizingTheContactEndsTheSessionAtOnce() throws Exception {
        Buyer a = signedIn();
        assertThat(a.browser().get("/me").status()).isEqualTo(200);
        status(a.contactId(), "ANONYMIZED");
        // 允许匿名的接口同样核对：按未登录继续
        assertThat(a.browser().get("/config").json().get("signedIn").asBoolean())
                .isFalse();
        assertThat(a.browser().get("/me").status()).isEqualTo(401);
        // 不只是被拒，会话已经没了
        status(a.contactId(), "ACTIVE");
        assertThat(a.browser().get("/me").status()).isEqualTo(401);

        Buyer b = signedIn();
        status(b.contactId(), "ANONYMIZED");
        Reply r = b.browser().get("/me");
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.json().get("code").asString()).isEqualTo("COMMON_UNAUTHENTICATED");
        // 同时没有了会话的上传要人机验证
        assertThat(b.browser().upload("a.pdf", pdf(), null).status()).isEqualTo(422);
    }

    /** 后台更正邮箱（b2b-#37）：旧会话立即失效，新邮箱验证、联系人重新 ACTIVE 之后也不复活。 */
    @Test
    void correctingTheEmailEndsOldSessionsForGood() throws Exception {
        Buyer idle = signedIn();
        Buyer busy = new Buyer(new Browser(), idle.email(), idle.inquiryNo(), idle.contactId());
        // 同一联系人的第二个浏览器
        busy.browser().get("/config");
        assertThat(busy.browser()
                        .post("/auth/link", Map.of("email", idle.email(), "language", "en", "turnstileToken", human()))
                        .status())
                .isEqualTo(202);
        assertThat(busy.browser()
                        .post("/auth/consume", Map.of("token", token(mailTo(idle.email(), "sign-in"))))
                        .status())
                .isEqualTo(200);
        assertThat(busy.browser().get("/me").status()).isEqualTo(200);

        String fresh = email();
        int version = jdbc.sql("SELECT version FROM b2b_contact WHERE id = ?")
                .param(idle.contactId())
                .query(Integer.class)
                .single();
        new TransactionTemplate(txManager)
                .executeWithoutResult(
                        x -> companies.correctEmail(idle.contactId(), version, fresh, new B2bViewer(1L, true)));
        assertThat(busy.browser().get("/config").json().get("signedIn").asBoolean())
                .isFalse();
        assertThat(busy.browser().get("/me").status()).isEqualTo(401);

        Browser owner = new Browser();
        Reply in = owner.post("/auth/consume", Map.of("token", token(mailTo(fresh, "verify your email"))));
        assertThat(in.status()).as(in.text()).isEqualTo(200);
        assertThat(owner.get("/me").json().get("email").asString()).isEqualTo(fresh);
        // 期间一个请求都没发过的旧浏览器
        assertThat(idle.browser().get("/me").status()).isEqualTo(401);
        assertThat(busy.browser().get("/me").status()).isEqualTo(401);
        assertThat(owner.get("/me").status()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 登录链接

    @Test
    void askingForALinkNeverTellsWhetherTheAddressIsKnown() throws Exception {
        Submitted known = submitted(new Browser());
        mailTo(known.email(), known.no());
        String unknown = email();
        List<Reply> replies = new ArrayList<>();
        // 联系人表被别的连接独占着：两种邮箱都有结果，说明同步部分不查它，耗时也就看不出是否登记
        try (Connection c = dataSource.getConnection();
                Statement lock = c.createStatement()) {
            lock.execute("LOCK TABLES b2b_contact WRITE, b2b_contact_token WRITE");
            try {
                for (String e : List.of(known.email(), unknown)) {
                    Browser b = new Browser();
                    b.get("/config");
                    replies.add(b.post("/auth/link", Map.of("email", e, "language", "en", "turnstileToken", human())));
                }
            } finally {
                lock.execute("UNLOCK TABLES");
            }
        }
        assertThat(replies.get(0).status()).isEqualTo(202);
        assertThat(replies.get(1).status()).isEqualTo(202);
        assertThat(replies.get(0).text()).isEqualTo(replies.get(1).text());
        assertThat(replies.get(0).json().get("cooldownSeconds").asInt()).isEqualTo(60);
        assertThat(headerNames(replies.get(0))).isEqualTo(headerNames(replies.get(1)));
        mailTo(known.email(), "sign-in");
        assertThat(mails(unknown)).isEmpty();
        // 询盘提交同样不透露：登记过与没登记过的邮箱，返回字段一样
        Reply again = new Browser().submit(key(), form(known.email()));
        Reply first = new Browser().submit(key(), form(email()));
        assertThat(again.status()).isEqualTo(201);
        assertThat(again.json().propertyNames()).isEqualTo(first.json().propertyNames());
        assertThat(headerNames(again)).isEqualTo(headerNames(first));
    }

    @Test
    void requestedLinkSignsIn() throws Exception {
        Submitted s = submitted(new Browser());
        token(mailTo(s.email(), s.no()));
        Browser b = new Browser();
        assertThat(b.zh().post("/auth/link", Map.of("email", s.email(), "language", "zh", "turnstileToken", human()))
                        .status())
                .isEqualTo(202);
        String text = await().atMost(WAIT)
                .until(
                        () -> {
                            for (JsonNode m : mails(s.email())) {
                                String t = mailpit(
                                                "/api/v1/message/" + m.get("ID").asString())
                                        .get("Text")
                                        .asString();
                                if (t.contains("/zh/account#t=")) {
                                    return t;
                                }
                            }
                            return null;
                        },
                        Objects::nonNull);
        assertThat(b.post("/auth/consume", Map.of("token", token(text))).status())
                .isEqualTo(200);
        assertThat(b.get("/me").status()).isEqualTo(200);
        assertThat(b.post("/auth/link", Map.of("email", "nope", "language", "en", "turnstileToken", human()))
                        .json()
                        .get("details")
                        .get("field")
                        .asString())
                .isEqualTo("email");
    }

    // ---------------------------------------------------------------- 幂等

    @Test
    void replaysReturnTheFirstNumberWhateverChangedAroundThem() throws Exception {
        String key = key();
        Map<String, Object> form = form(email());
        Browser b = new Browser();
        Reply first = b.submit(key, form);
        assertThat(first.status()).as(first.text()).isEqualTo(201);
        String no = first.json().get("inquiryNo").asString();

        // 一模一样（令牌已经用掉）
        assertThat(b.submit(key, form).text()).isEqualTo(first.text());
        // 换了网络、没有令牌、刷新过页面（来源页与 UTM 变了）
        Map<String, Object> retry = new LinkedHashMap<>(form);
        retry.remove("turnstileToken");
        retry.put("sourcePage", SITE + "/other");
        retry.put("utm", Map.of("source", "mail"));
        Reply elsewhere = new Browser().submit(key, retry);
        assertThat(elsewhere.status()).as(elsewhere.text()).isEqualTo(201);
        assertThat(elsewhere.json().get("inquiryNo").asString()).isEqualTo(no);
        // 登录之后（另一位联系人也一样）
        Buyer buyer = signedIn();
        assertThat(buyer.browser().submit(key, retry).json().get("inquiryNo").asString())
                .isEqualTo(no);
        // Redis 里的记录没了：领域按请求号认出来，仍是同一个号，也不用再过人机验证
        Set<String> stored = redis.keys("idem:*" + key);
        assertThat(stored).isNotEmpty();
        redis.delete(stored);
        Reply later = new Browser().submit(key, retry);
        assertThat(later.status()).as(later.text()).isEqualTo(201);
        assertThat(later.json().get("inquiryNo").asString()).isEqualTo(no);

        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE request_id = ?", key))
                .isEqualTo(1);
        String email = String.valueOf(form.get("email"));
        mailTo(email, no);
        assertThat(mails(email)).hasSize(1);

        // 同一个键换了内容
        Map<String, Object> changed = new LinkedHashMap<>(form);
        changed.put("message", "Something else");
        Reply reused = new Browser().zh().submit(key, changed);
        assertThat(reused.status()).isEqualTo(422);
        redis.delete(redis.keys("idem:*" + key));
        assertThat(new Browser().submit(key, changed).json().get("code").asString())
                .as("领域的判定也在人机验证之前")
                .isEqualTo("COMMON_IDEMPOTENCY_KEY_REUSED");
        assertThat(reused.json().get("code").asString()).isEqualTo("COMMON_IDEMPOTENCY_KEY_REUSED");
        assertThat(reused.json().get("message").asString()).isEqualTo("该请求键已用于另一个不同的请求。");
    }

    /** 自己的：匿名提交，登录后重试同一个键。 */
    @Test
    void retryingAfterSigningInKeepsTheNumber() throws Exception {
        Submitted s = submitted(new Browser());
        Browser b = new Browser();
        assertThat(b.post("/auth/consume", Map.of("token", token(mailTo(s.email(), s.no()))))
                        .status())
                .isEqualTo(200);
        Reply r = b.submit(s.key(), s.form());
        assertThat(r.status()).as(r.text()).isEqualTo(201);
        assertThat(r.json().get("inquiryNo").asString()).isEqualTo(s.no());
        assertThat(b.get("/me/inquiries").json().get("total").asLong()).isEqualTo(1);
    }

    @Test
    void keyIsRequiredAndAFailedAttemptDoesNotUseItUp() throws Exception {
        Browser b = new Browser();
        Map<String, Object> form = form(email());
        for (String bad : Arrays.asList(null, "short", "has spaces here", "x".repeat(65))) {
            Reply r = b.submit(bad, form);
            assertThat(r.status()).isEqualTo(400);
            assertThat(r.json().get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
        }
        String key = key();
        Map<String, Object> refused = new LinkedHashMap<>(form);
        refused.put("turnstileToken", "bad");
        assertThat(b.submit(key, refused).status()).isEqualTo(422);
        // 换一个新令牌重试同一个键
        Reply ok = b.submit(key, form);
        assertThat(ok.status()).as(ok.text()).isEqualTo(201);
    }

    // ---------------------------------------------------------------- 校验与文案

    @Test
    void invalidFieldsAreNamedInTheLanguageOfTheRequest() throws Exception {
        Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("type", "BULK");
        wrong.put("consent", false);
        wrong.put("email", "not-an-address");
        wrong.put("company", " ");
        wrong.put("message", "x".repeat(4001));
        wrong.put("language", "fr");
        wrong.put(
                "listingSlugs",
                java.util.stream.IntStream.range(0, 31).mapToObj(i -> "p-" + i).toList());
        wrong.put("consentVersion", "");
        for (Map.Entry<String, Object> w : wrong.entrySet()) {
            Map<String, Object> form = form(email());
            form.put(w.getKey(), w.getValue());
            Reply en = new Browser().submit(key(), form);
            assertThat(en.status()).as(w.getKey()).isEqualTo(400);
            assertThat(en.json().get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
            assertThat(en.json().get("details").get("field").asString()).isEqualTo(w.getKey());
            assertThat(en.json().get("message").asString()).isEqualTo("Check this field: " + w.getKey() + ".");
            form.put("turnstileToken", human());
            assertThat(new Browser()
                            .zh()
                            .submit(key(), form)
                            .json()
                            .get("message")
                            .asString())
                    .isEqualTo("请检查该字段：" + w.getKey() + "。");
        }
        Map<String, Object> expired = form(email());
        expired.put("uploadTokens", List.of("z".repeat(43)));
        Reply r = new Browser().zh().submit(key(), expired);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.json().get("code").asString()).isEqualTo("B2B_UPLOAD_INVALID");
        assertThat(r.json().get("message").asString()).isEqualTo("有附件已过期，请重新上传。");
        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE language = 'fr'"))
                .isZero();

        Reply notAcceptable = new Browser().get("/config", "Accept", "application/pdf");
        assertThat(notAcceptable.status()).isEqualTo(406);
        assertThat(notAcceptable.header("Content-Type")).startsWith("application/json");
        // 不是 JSON、不是 application/json：都是 JSON 的错误体
        Browser b = new Browser();
        for (String type : List.of("application/json", "text/plain")) {
            Reply bad =
                    b.send("POST", "/inquiries", "{oops".getBytes(), "Content-Type", type, "Idempotency-Key", key());
            assertThat(bad.status()).as(type).isEqualTo(type.startsWith("text") ? 415 : 400);
            assertThat(bad.json().get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
            assertThat(bad.header("Content-Type")).startsWith("application/json");
        }
    }

    // ---------------------------------------------------------------- 防刷

    @Test
    void honeypotLooksLikeSuccessAndStoresNothing() throws Exception {
        double before = meters.counter("shop.b2b.honeypot").count();
        String email = email();
        Map<String, Object> form = form(email);
        form.put("website", "https://spam.example.test");
        form.remove("turnstileToken");
        String key = key();
        Reply r = new Browser().submit(key, form);
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.json().get("inquiryNo").asString()).matches("IQ[0-9A-Z]{8,18}");
        assertThat(r.json().get("accountEnabled").asBoolean()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE request_id = ?", key))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM b2b_inquiry WHERE inquiry_no = ?",
                        r.json().get("inquiryNo").asString()))
                .isZero();
        assertThat(mails(email)).isEmpty();
        assertThat(meters.counter("shop.b2b.honeypot").count()).isEqualTo(before + 1);
        // 误填的真人清掉后重试同一个键，照样能提交
        form.put("website", "");
        form.put("turnstileToken", human());
        Reply real = new Browser().submit(key, form);
        assertThat(real.status()).isEqualTo(201);
        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE request_id = ?", key))
                .isEqualTo(1);
    }

    @Test
    void theHumanCheckIsRequired() throws Exception {
        for (String token : Arrays.asList(null, "", "bad")) {
            Browser b = new Browser();
            Map<String, Object> form = form(email());
            form.put("turnstileToken", token);
            String key = key();
            Reply inquiry = b.submit(key, form);
            Map<String, Object> link = new HashMap<>(Map.of("email", email(), "language", "en"));
            link.put("turnstileToken", token);
            for (Reply r : List.of(inquiry, b.post("/auth/link", link), b.upload("a.pdf", pdf(), token))) {
                assertThat(r.status()).as(r.text()).isEqualTo(422);
                assertThat(r.json().get("code").asString()).isEqualTo("B2B_HUMAN_CHECK_FAILED");
                assertThat(r.json().get("message").asString())
                        .isEqualTo("Please complete the verification and try again.");
            }
            assertThat(b.zh().submit(key, form).json().get("message").asString())
                    .isEqualTo("请完成验证后重试。");
            assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE request_id = ?", key))
                    .isZero();
        }
        // 已登录的上传不用；询盘仍然要
        Buyer buyer = signedIn();
        assertThat(buyer.browser().upload("a.pdf", pdf(), null).status()).isEqualTo(201);
        Map<String, Object> form = form(email());
        form.remove("turnstileToken");
        assertThat(buyer.browser().submit(key(), form).status()).isEqualTo(422);
    }

    @Test
    void blockedSubmittersAreRefusedWithoutAReason() throws Exception {
        Browser b = new Browser();
        riskAdmin.addBlock(new AddBlockCommand(uid(), BlockType.IP, b.ip, "spam", null, 1L));
        String key = key();
        Reply r = b.submit(key, form(email()));
        assertThat(r.status()).as(r.text()).isEqualTo(403);
        assertThat(r.json().get("code").asString()).isEqualTo("B2B_SUBMIT_BLOCKED");
        assertThat(r.json().get("message").asString())
                .isEqualTo("We could not accept this request. Please contact us by email.");
        assertThat(r.json().get("details")).isNull();
        assertThat(b.zh().submit(key, form(email())).json().get("message").asString())
                .isEqualTo("暂时无法受理该请求，请通过邮件联系我们。");
        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE request_id = ?", key))
                .isZero();
    }

    @Test
    void oneAddressIsCappedPerDayWhateverTheNetwork() throws Exception {
        config("b2b.limit.inquiry-email-daily", "2");
        config("b2b.limit.login-link-email-daily", "2");
        try {
            String email = email();
            String key = key();
            Map<String, Object> form = form(email);
            assertThat(new Browser().submit(key, form).status()).isEqualTo(201);
            // 大小写与空白不同的写法算同一个邮箱
            assertThat(new Browser()
                            .submit(key(), form(" " + email.toUpperCase(java.util.Locale.ROOT)))
                            .status())
                    .isEqualTo(201);
            Reply third = until429(() -> new Browser().zh().submit(key(), form(email)), 3);
            assertThat(third.json().get("code").asString()).isEqualTo("COMMON_RATE_LIMITED");
            assertThat(third.json().get("message").asString()).isEqualTo("操作太频繁，请稍后再试。");
            assertThat(third.header("Retry-After")).matches("[1-9]\\d*");
            // 已经收下的那条重放不受影响
            assertThat(new Browser().submit(key, form).status()).isEqualTo(201);
            // 登录链接另计；没登记的邮箱一样计数
            for (String e : List.of(email, email())) {
                int refused = 0;
                for (int i = 0; i < 4; i++) {
                    Reply r = new Browser()
                            .post("/auth/link", Map.of("email", e, "language", "en", "turnstileToken", human()));
                    refused += r.status() == 429 ? 1 : 0;
                }
                assertThat(refused).as("每个 UTC 日 2 次（跨零点时可能多放）").isGreaterThanOrEqualTo(1);
            }
        } finally {
            config("b2b.limit.inquiry-email-daily", "20");
            config("b2b.limit.login-link-email-daily", "20");
        }
    }

    /** 没过人机验证的请求不占别人邮箱的次数。 */
    @Test
    void failedChecksDoNotUseUpSomeoneElsesAddress() throws Exception {
        config("b2b.limit.login-link-email-daily", "1");
        try {
            String email = email();
            for (int i = 0; i < 3; i++) {
                assertThat(new Browser()
                                .post("/auth/link", Map.of("email", email, "language", "en", "turnstileToken", "bad"))
                                .status())
                        .isEqualTo(422);
            }
            assertThat(new Browser()
                            .post("/auth/link", Map.of("email", email, "language", "en", "turnstileToken", human()))
                            .status())
                    .isEqualTo(202);
        } finally {
            config("b2b.limit.login-link-email-daily", "20");
        }
    }

    @Test
    void oneNetworkIsLimited() throws Exception {
        Browser link = new Browser();
        Reply r = until429(
                () -> link.post("/auth/link", Map.of("email", email(), "language", "en", "turnstileToken", human())),
                22);
        assertThat(r.header("Retry-After")).matches("[1-9]\\d*");
        assertThat(r.header("Content-Type")).startsWith("application/json");
        Browser consume = new Browser();
        until429(() -> consume.post("/auth/consume", Map.of("token", "guess-" + uid())), 42);
        Browser inquiry = new Browser();
        until429(() -> inquiry.submit(key(), refused()), 42);
        // 上传在读请求体之前就限频：大文件也拿到完整的 429
        Browser upload = new Browser();
        until429(() -> upload.upload("a.txt", "x".getBytes(StandardCharsets.UTF_8), human()), 62);
        assertThat(upload.upload("a.pdf", big(11 * 1024 * 1024), human()).status())
                .isEqualTo(429);
    }

    /** 已登录按联系人计：换网络绕不开，同一出口的匿名流量也不挤占。 */
    @Test
    void signedInBuyersAreCountedByContact() throws Exception {
        Buyer buyer = signedIn();
        Browser anonymous = new Browser();
        Browser sameNetwork = new Browser(buyer.browser().cookies, anonymous.ip, "en-US");
        until429(() -> anonymous.submit(key(), refused()), 42);
        assertThat(sameNetwork.submit(key(), refused()).status()).isEqualTo(400);
        until429(() -> new Browser(buyer.browser().cookies, randomIp(), "en-US").submit(key(), refused()), 42);

        Buyer other = signedIn();
        config("b2b.limit.inquiry-email-daily", "1");
        try {
            // 表单里换邮箱也绕不开每日上限
            until429(() -> other.browser().submit(key(), form(email())), 4);
            // 被人匿名占满自己邮箱的次数，不影响登录后提交
            Buyer third = signedIn();
            until429(() -> new Browser().submit(key(), form(third.email())), 4);
            assertThat(third.browser().submit(key(), form(third.email())).status())
                    .isEqualTo(201);
        } finally {
            config("b2b.limit.inquiry-email-daily", "20");
        }
    }

    @Test
    void honeypotSubmissionsAreLimitedLikeAnyOther() throws Exception {
        Browser b = new Browser();
        Map<String, Object> form = form(email());
        form.put("website", "x");
        assertThat(b.submit(key(), form).status()).isEqualTo(201);
        until429(() -> b.submit(key(), form), 42);
    }

    /** 双击：并发的同一个键只落一条，其余要么同号要么“处理中”。 */
    @Test
    void doubleClicksCreateOneInquiry() throws Exception {
        String key = key();
        Map<String, Object> form = form(email());
        Browser b = new Browser();
        b.get("/config");
        Set<String> numbers = new HashSet<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Reply>> all = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Browser one = new Browser(new HashMap<>(b.cookies), randomIp(), "en-US");
                all.add(pool.submit(() -> {
                    go.await();
                    return one.submit(key, form);
                }));
            }
            go.countDown();
            for (Future<Reply> f : all) {
                Reply r = f.get(60, TimeUnit.SECONDS);
                assertThat(r.status()).as(r.text()).isIn(201, 409);
                if (r.status() == 201) {
                    numbers.add(r.json().get("inquiryNo").asString());
                } else {
                    assertThat(r.json().get("code").asString()).isEqualTo("COMMON_IDEMPOTENCY_IN_PROGRESS");
                }
            }
        }
        assertThat(numbers).hasSize(1);
        assertThat(b.submit(key, form).json().get("inquiryNo").asString()).isIn(numbers);
        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE request_id = ?", key))
                .isEqualTo(1);
    }

    @Test
    void aRepeatWhileTheFirstIsStillRunningIsToldToWait() throws Exception {
        String key = key();
        Map<String, Object> form = form(email());
        form.put("turnstileToken", "ok-slow-" + uid());
        Browser b = new Browser();
        b.get("/config");
        human.waiting.set(0);
        human.gate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Reply> first = pool.submit(() -> b.submit(key, form));
            try {
                await().atMost(WAIT).until(() -> human.waiting.get() == 1);
                Reply busy = new Browser().zh().submit(key, form);
                assertThat(busy.status()).isEqualTo(409);
                assertThat(busy.json().get("code").asString()).isEqualTo("COMMON_IDEMPOTENCY_IN_PROGRESS");
                assertThat(busy.json().get("message").asString()).isEqualTo("请求正在处理中，请稍候。");
            } finally {
                human.gate.countDown();
            }
            Reply done = first.get(60, TimeUnit.SECONDS);
            assertThat(done.status()).as(done.text()).isEqualTo(201);
            assertThat(new Browser().submit(key, form).text()).isEqualTo(done.text());
        }
    }

    // ---------------------------------------------------------------- 开关

    @Test
    void everythingIsNotFoundWhileTheSwitchIsOff() throws Exception {
        Buyer buyer = signedIn();
        flag("b2b.inquiry", false);
        for (Reply r :
                List.of(new Browser().submit(key(), form(email())), new Browser().upload("a.pdf", pdf(), human()))) {
            notFound(r);
        }
        assertThat(new Browser().submit("bad", Map.of()).status())
                .as("开关先于一切校验")
                .isEqualTo(404);
        flag("b2b.inquiry", true);
        flag("b2b.account", false);
        for (Browser b : List.of(new Browser(), buyer.browser())) {
            notFound(b.get("/me"));
            notFound(b.put("/me", Map.of()));
            notFound(b.get("/me/inquiries"));
            notFound(b.get("/me/inquiries/" + buyer.inquiryNo()));
            notFound(b.get("/me/quotes/QT12345678/pdf"));
            notFound(b.post("/auth/link", Map.of("email", email(), "language", "en", "turnstileToken", human())));
            notFound(b.post("/auth/consume", Map.of("token", "x")));
            notFound(b.post("/auth/logout", null));
        }
        // 账户关着：已有会话按匿名，询盘照收，返回里说明没有账户
        assertThat(buyer.browser().get("/config").json().get("signedIn").asBoolean())
                .isFalse();
        assertThat(buyer.browser().upload("a.pdf", pdf(), null).status()).isEqualTo(422);
        Reply r = new Browser().submit(key(), form(email()));
        assertThat(r.status()).as(r.text()).isEqualTo(201);
        assertThat(r.json().get("accountEnabled").asBoolean()).isFalse();
    }

    // ---------------------------------------------------------------- 上传

    @Test
    void uploadsAreCheckedAndTooLargeOnesAre413() throws Exception {
        for (byte[] body : List.of(
                // 超过 b2b.upload.max-bytes，没超过 multipart 上限
                big(10 * 1024 * 1024 + 1),
                // 超过 multipart 上限
                big(12 * 1024 * 1024 + 1))) {
            Reply r = new Browser().zh().upload("a.pdf", body, human());
            assertThat(r.status()).as(r.text()).isEqualTo(413);
            assertThat(r.header("Content-Type")).startsWith("application/json");
            assertThat(r.json().get("code").asString()).isEqualTo("B2B_UPLOAD_TOO_LARGE");
            assertThat(r.json().get("message").asString()).isEqualTo("文件太大。");
        }
        // 正好 10MB 收
        assertThat(new Browser().upload("a.pdf", big(10 * 1024 * 1024), human()).status())
                .isEqualTo(201);

        Reply type = new Browser().upload("a.pdf", "plain text".getBytes(StandardCharsets.UTF_8), human());
        assertThat(type.status()).isEqualTo(400);
        assertThat(type.json().get("code").asString()).isEqualTo("B2B_UPLOAD_TYPE");

        // 不是 multipart、字段名不对、两个文件、残缺的请求体
        Browser b = new Browser();
        List<Reply> bad = new ArrayList<>();
        bad.add(b.post("/uploads", Map.of("file", "x")));
        bad.add(b.multipart("/uploads", part("other", "a.pdf", pdf())));
        bad.add(b.multipart("/uploads", part("file", "a.pdf", pdf()), part("file", "b.pdf", pdf())));
        bad.add(b.multipart("/uploads"));
        bad.add(b.send(
                "POST",
                "/uploads",
                "--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.pdf\"\r\n\r\nabc".getBytes(),
                "Content-Type",
                "multipart/form-data; boundary=x"));
        for (Reply r : bad) {
            assertThat(r.status()).as(r.text()).isEqualTo(400);
            assertThat(r.json().get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
            assertThat(r.json().get("details").get("field").asString()).isEqualTo("file");
        }
    }

    /** 同时在内存里处理的上传有上限：占满后等一会儿就 429，放开后照常。 */
    @Test
    void uploadsInProgressAreCapped() throws Exception {
        storage.waiting.set(0);
        CountDownLatch gate = new CountDownLatch(1);
        storage.gate = gate;
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<Future<Reply>> running = new ArrayList<>();
            try {
                for (int i = 0; i < 4; i++) {
                    Browser b = new Browser();
                    b.get("/config");
                    running.add(pool.submit(() -> b.upload("a.pdf", pdf(), human())));
                }
                await().atMost(WAIT).until(() -> storage.waiting.get() == 4);
                Reply busy = new Browser().zh().upload("a.pdf", pdf(), human());
                assertThat(busy.status()).as(busy.text()).isEqualTo(429);
                assertThat(busy.json().get("code").asString()).isEqualTo("COMMON_RATE_LIMITED");
                assertThat(busy.json().get("message").asString()).isEqualTo("操作太频繁，请稍后再试。");
                assertThat(busy.header("Retry-After")).isEqualTo("5");
                // 太大的不等名额
                assertThat(new Browser()
                                .upload("a.pdf", big(10 * 1024 * 1024 + 1), human())
                                .status())
                        .isEqualTo(413);
            } finally {
                storage.gate = null;
                gate.countDown();
            }
            for (Future<Reply> f : running) {
                assertThat(f.get(60, TimeUnit.SECONDS).status()).isEqualTo(201);
            }
        }
        // 名额都还回来了（失败的也还）
        for (int i = 0; i < 6; i++) {
            assertThat(new Browser()
                            .upload("a.txt", "x".getBytes(StandardCharsets.UTF_8), human())
                            .status())
                    .isEqualTo(400);
        }
        assertThat(new Browser().upload("a.pdf", pdf(), human()).status()).isEqualTo(201);
    }

    /** 上传以外的请求体上限 256KB：声明了长度的、没声明的（分块）、写法变体都挡。 */
    @Test
    void otherBodiesAreLimited() throws Exception {
        Browser b = new Browser();
        Map<String, Object> form = form(email());
        form.put("message", "x".repeat(300 * 1024));
        byte[] large = json.writeValueAsBytes(form);
        for (String path : List.of(API + "/inquiries", "/api/b2b;x/v1/inquiries", API + "/auth/consume")) {
            for (boolean chunked : List.of(false, true)) {
                Reply r = b.zh(chunked)
                        .raw("POST", path, large, "Content-Type", "application/json", "Idempotency-Key", key());
                assertThat(r.status()).as(path + " " + chunked).isEqualTo(413);
                assertThat(r.header("Content-Type")).startsWith("application/json");
                assertThat(r.header("Cache-Control")).contains("no-store");
                assertThat(r.json().get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
                assertThat(r.json().get("message").asString()).isEqualTo("请求内容太大。");
            }
        }
        // 没超的照常读到（分块的也是）
        for (boolean chunked : List.of(false, true)) {
            Reply r = b.zh(chunked).submit(key(), form(email()));
            assertThat(r.status()).as(r.text()).isEqualTo(201);
        }
        Map<String, Object> edge = form(email());
        edge.put("message", "");
        int room = 256 * 1024 - json.writeValueAsBytes(edge).length;
        edge.put("message", "x".repeat(room));
        assertThat(json.writeValueAsBytes(edge)).hasSize(256 * 1024);
        assertThat(b.submit(key(), edge).json().get("details").get("field").asString())
                .as("正好 256KB：读到了，按字段长度拒")
                .isEqualTo("message");
        edge.put("message", "x".repeat(room + 1));
        assertThat(b.submit(key(), edge).status()).isEqualTo(413);
    }

    /** 大上限只给上传接口：别的路径（含零售）超过 1MB 的 multipart 一律 413，小的照旧。 */
    @Test
    void theLargeMultipartLimitIsForUploadsOnly() throws Exception {
        Browser b = new Browser();
        byte[] large = b.multipartBody(part("file", "a.pdf", big(2 * 1024 * 1024)));
        for (String path : List.of(
                API + "/inquiries",
                "/api/buyer/v1/auth/otp/send",
                "/api/admin/v1/auth/login",
                "/webhooks/stripe",
                API + "/uploads/x")) {
            Reply r = b.raw("POST", path, large, "Content-Type", b.multipartType());
            assertThat(r.status()).as(path).isEqualTo(413);
            assertThat(r.header("Cache-Control")).contains("no-store");
            assertThat(r.header("Cache-Control")).contains("no-store");
            assertThat(r.json().get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
        }
        Reply small = b.multipart("/inquiries", part("file", "a.pdf", pdf()));
        assertThat(small.status()).isEqualTo(400);
        // 换个写法的上传路径仍然是上传接口
        assertThat(b.raw(
                                "POST",
                                "/api/b2b;x/v1/uploads",
                                b.multipartBody(
                                        part("file", "a.pdf", big(2 * 1024 * 1024)),
                                        part("turnstileToken", null, human().getBytes(StandardCharsets.UTF_8))),
                                "Content-Type",
                                b.multipartType())
                        .status())
                .isEqualTo(201);
    }

    // ---------------------------------------------------------------- CSRF

    @Test
    void anonymousWritesNeedTheToken() throws Exception {
        Browser b = new Browser();
        b.sendsToken = false;
        for (Reply r : List.of(
                b.submit(key(), form(email())),
                b.upload("a.pdf", pdf(), human()),
                b.post("/auth/link", Map.of("email", email(), "language", "en", "turnstileToken", human())),
                b.post("/auth/logout", null))) {
            assertThat(r.status()).isEqualTo(403);
            assertThat(r.json().get("code").asString()).isEqualTo("COMMON_FORBIDDEN");
        }
    }

    // ---------------------------------------------------------------- 工具

    record Reply(HttpResponse<byte[]> raw, JsonMapper mapper) {
        int status() {
            return raw.statusCode();
        }

        String text() {
            return new String(raw.body(), StandardCharsets.UTF_8);
        }

        JsonNode json() {
            return mapper.readTree(raw.body());
        }

        String header(String name) {
            return raw.headers().firstValue(name).orElse("");
        }

        String setCookie(String name) {
            return raw.headers().allValues("Set-Cookie").stream()
                    .filter(c -> c.startsWith(name + "="))
                    .findFirst()
                    .orElse("");
        }
    }

    record Part(String name, String fileName, byte[] bytes) {}

    static Part part(String name, String fileName, byte[] bytes) {
        return new Part(name, fileName, bytes);
    }

    /** 一个访客浏览器：自己的 IP、Cookie 与语言；写请求先拿 CSRF 令牌。 */
    class Browser {
        final Map<String, String> cookies;
        final String ip;
        final String language;
        boolean sendsToken = true;
        boolean chunked;

        Browser() {
            this(new HashMap<>(), randomIp(), "en-US");
        }

        Browser(Map<String, String> cookies, String ip, String language) {
            this.cookies = cookies;
            this.ip = ip;
            this.language = language;
        }

        Browser zh(boolean chunkedBody) {
            Browser b = zh();
            b.chunked = chunkedBody;
            return b;
        }

        Browser zh() {
            return new Browser(cookies, ip, "zh-CN");
        }

        String cookie(String name) {
            return cookies.get(name);
        }

        Reply get(String path, String... headers) throws Exception {
            return send("GET", path, null, headers);
        }

        Reply post(String path, Object body) throws Exception {
            return body == null
                    ? send("POST", path, new byte[0])
                    : send("POST", path, json.writeValueAsBytes(body), "Content-Type", "application/json");
        }

        Reply put(String path, Object body) throws Exception {
            return send("PUT", path, json.writeValueAsBytes(body), "Content-Type", "application/json");
        }

        Reply submit(String key, Map<String, Object> form) throws Exception {
            byte[] body = json.writeValueAsBytes(form);
            return key == null
                    ? send("POST", "/inquiries", body, "Content-Type", "application/json")
                    : send("POST", "/inquiries", body, "Content-Type", "application/json", "Idempotency-Key", key);
        }

        Reply upload(String fileName, byte[] bytes, String turnstileToken) throws Exception {
            return turnstileToken == null
                    ? multipart("/uploads", part("file", fileName, bytes))
                    : multipart(
                            "/uploads",
                            part("file", fileName, bytes),
                            part("turnstileToken", null, turnstileToken.getBytes(StandardCharsets.UTF_8)));
        }

        Reply multipart(String path, Part... parts) throws Exception {
            return send("POST", path, multipartBody(parts), "Content-Type", multipartType());
        }

        String multipartType() {
            return "multipart/form-data; boundary=b2b-it-boundary";
        }

        byte[] multipartBody(Part... parts) throws Exception {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (Part p : parts) {
                String head = "--b2b-it-boundary\r\nContent-Disposition: form-data; name=\"" + p.name() + "\""
                        + (p.fileName() == null
                                ? ""
                                : "; filename=\"" + p.fileName() + "\"\r\nContent-Type: application/octet-stream")
                        + "\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.UTF_8));
                out.write(p.bytes());
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write("--b2b-it-boundary--\r\n".getBytes(StandardCharsets.UTF_8));
            return out.toByteArray();
        }

        Reply send(String method, String path, byte[] body, String... headers) throws Exception {
            return raw(method, API + path, body, headers);
        }

        Reply raw(String method, String path, byte[] body, String... headers) throws Exception {
            if (body != null && sendsToken && !cookies.containsKey("XSRF-TOKEN")) {
                raw("GET", API + "/config", null);
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(60))
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : chunked
                                            ? HttpRequest.BodyPublishers.ofInputStream(
                                                    () -> new ByteArrayInputStream(body))
                                            : HttpRequest.BodyPublishers.ofByteArray(body))
                    .header("X-Edge-Key", EDGE)
                    .header("X-Edge-Client-IP", ip)
                    .header("Accept-Language", language);
            boolean accept = false;
            for (int i = 0; i + 1 < headers.length; i += 2) {
                b.header(headers[i], headers[i + 1]);
                accept |= "Accept".equals(headers[i]);
            }
            if (!accept) {
                b.header("Accept", "application/json");
            }
            if (body != null) {
                b.header("Origin", SITE);
                if (sendsToken) {
                    b.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN"));
                }
            }
            if (!cookies.isEmpty()) {
                StringBuilder c = new StringBuilder();
                cookies.forEach((k, v) ->
                        c.append(c.isEmpty() ? "" : "; ").append(k).append('=').append(v));
                b.header("Cookie", c.toString());
            }
            HttpResponse<byte[]> r = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            for (String set : r.headers().allValues("Set-Cookie")) {
                String name = set.substring(0, set.indexOf('='));
                String value = set.substring(set.indexOf('=') + 1, set.indexOf(';'));
                if (value.isEmpty() || set.contains("Max-Age=0")) {
                    cookies.remove(name);
                } else {
                    cookies.put(name, value);
                }
            }
            return new Reply(r, json);
        }
    }

    interface Call {
        Reply run() throws Exception;
    }

    /** 固定窗口可能刚好翻过去，所以最多试到两个窗口的量。 */
    static Reply until429(Call call, int max) throws Exception {
        Reply r = null;
        for (int i = 0; i < max; i++) {
            r = call.run();
            if (r.status() == 429) {
                return r;
            }
        }
        throw new AssertionError("no 429 after " + max + " calls, last=" + (r == null ? "-" : r.text()));
    }

    record Submitted(String email, String key, Map<String, Object> form, String no) {}

    Submitted submitted(Browser b) throws Exception {
        String email = email();
        String key = key();
        Map<String, Object> form = form(email);
        Reply r = b.submit(key, form);
        assertThat(r.status()).as(r.text()).isEqualTo(201);
        return new Submitted(email, key, form, r.json().get("inquiryNo").asString());
    }

    record Buyer(Browser browser, String email, String inquiryNo, long contactId) {}

    Buyer signedIn() throws Exception {
        Browser b = new Browser();
        Submitted s = submitted(b);
        Reply r = b.post("/auth/consume", Map.of("token", token(mailTo(s.email(), s.no()))));
        assertThat(r.status()).as(r.text()).isEqualTo(200);
        return new Buyer(
                b,
                s.email(),
                s.no(),
                jdbc.sql("SELECT contact_id FROM b2b_inquiry WHERE inquiry_no = ?")
                        .param(s.no())
                        .query(Long.class)
                        .single());
    }

    static Map<String, Object> form(String email) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("type", "WHOLESALE");
        f.put("company", "Acme Gifts");
        f.put("contactName", "Jane Buyer");
        f.put("email", email);
        f.put("market", "United States");
        f.put("quantityNote", "5000");
        f.put("message", "Need samples first.");
        f.put("listingSlugs", List.of());
        f.put("uploadTokens", List.of());
        f.put("language", "en");
        f.put("sourcePage", SITE + "/buyer-inquiry");
        f.put("consentVersion", "2026-11");
        f.put("consent", true);
        f.put("turnstileToken", human());
        f.put("website", "");
        return f;
    }

    /** 过了限频就因 consent 被拒的提交，只用来数次数。 */
    static Map<String, Object> refused() {
        Map<String, Object> f = form(email());
        f.put("consent", false);
        return f;
    }

    void notFound(Reply r) {
        assertThat(r.status()).as(r.text()).isEqualTo(404);
        assertThat(r.json().get("code").asString()).isEqualTo("COMMON_NOT_FOUND");
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on, key)
                .update();
        flags.invalidate();
    }

    void config(String key, String value) {
        assertThat(jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                        .params(value, key)
                        .update())
                .as("%s 由迁移给初值", key)
                .isEqualTo(1);
        sysConfig.invalidate();
    }

    void status(long contactId, String status) {
        jdbc.sql("UPDATE b2b_contact SET status = ? WHERE id = ?")
                .params(status, contactId)
                .update();
    }

    long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    static <S extends Session> void plant(FindByIndexNameSessionRepository<S> repo, String id, String k, String v) {
        S s = repo.findById(id);
        s.setAttribute(k, v);
        repo.save(s);
    }

    String listing(String en, String zh) {
        String slug = "p-" + uid();
        jdbc.sql("INSERT INTO b2b_listing (id, family_id, ref_no, slug, category_id, sort, content, status, version,"
                        + " created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, 1, ?, ?, 1, 0, ?, 'PUBLISHED', 0, 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(
                        System.nanoTime(),
                        "VS-" + uid(),
                        slug,
                        "{\"title\":{\"en\":\"" + en + "\",\"zh\":\"" + zh + "\"}}")
                .update();
        return slug;
    }

    static Set<String> headerNames(Reply r) {
        Set<String> names = new HashSet<>(r.raw().headers().map().keySet());
        names.remove("date");
        return names;
    }

    static byte[] pdf() {
        return "%PDF-1.7\nminimal test document".getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] big(int size) {
        return Arrays.copyOf(pdf(), size);
    }

    static String human() {
        return "ok-" + UUID.randomUUID();
    }

    static String key() {
        return "it-" + uid();
    }

    static String uid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    static String email() {
        return "buyer." + uid() + "@acme-" + uid() + ".com";
    }

    static String randomIp() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "2001:db8:%x:%x::%x".formatted(r.nextInt(1, 0xffff), r.nextInt(1, 0xffff), r.nextInt(1, 0xffff));
    }

    static String token(String text) {
        Matcher m = LINK.matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(2);
    }

    /** 等到这个地址收到主题含 subject 的信，返回正文。 */
    String mailTo(String address, String subject) {
        return await().atMost(WAIT)
                .pollInterval(Duration.ofMillis(200))
                .until(
                        () -> {
                            for (JsonNode m : mails(address)) {
                                if (m.get("Subject").asString().contains(subject)) {
                                    return mailpit("/api/v1/message/"
                                                    + m.get("ID").asString())
                                            .get("Text")
                                            .asString();
                                }
                            }
                            return null;
                        },
                        Objects::nonNull);
    }

    List<JsonNode> mails(String address) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        mailpit("/api/v1/search?limit=200&query=" + URLEncoder.encode("to:\"" + address + "\"", StandardCharsets.UTF_8))
                .get("messages")
                .forEach(out::add);
        return out;
    }

    JsonNode mailpit(String path) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        return json.readTree(http.send(
                        HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                .body());
    }
}
