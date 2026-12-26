package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.AttachmentApi;
import com.yuanyuan.b2b.api.AttachmentApi.AttachmentContent;
import com.yuanyuan.b2b.api.AttachmentApi.UploadReceipt;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.api.ContactApi.ContactProfile;
import com.yuanyuan.b2b.api.ContactApi.UpdateContactCommand;
import com.yuanyuan.b2b.api.ContactAuthApi;
import com.yuanyuan.b2b.api.ContactAuthApi.ContactSession;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquiryApi.MyInquiry;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityStatus.BuyerStatus;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.events.b2b.OpportunityMovedToSales;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.CreateAccountCommand;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 2 T5：采购商、询盘、商机生成（幂等、去重、分派、会话并入、邮件链接、附件、密文）。真实 MySQL 与 SMTP（Mailpit）。 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.site-url=https://site.example.test/",
            "shop.admin.base-url=https://admin.example.test",
            "shop.notification.ops-email=" + B2bInquiryIntegrationTest.OPS
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bInquiryIntegrationTest {

    static final Duration WAIT = Duration.ofSeconds(30);
    static final Pattern LINK = Pattern.compile("https://site\\.example\\.test(/zh)?/account#t=([A-Za-z0-9_-]{43})");
    static final String OPS = "ops.b2b@example.test";
    static final long SALES_ROLE = 32L;
    static final long LEAD_ROLE = 33L;
    static final long ADMIN_ROLE = 1L;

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
    }

    /** 内存对象存储：可以看到落了哪些键、类型，可注入删除失败。 */
    static class MemoryStorage implements ObjectStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final Map<String, String> types = new ConcurrentHashMap<>();
        volatile boolean deleteFails;

        @Override
        public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
            return new PresignedPut("https://storage.example.test/" + key, Instant.now());
        }

        @Override
        public void put(String key, String contentType, byte[] content) {
            objects.put(key, content);
            types.put(key, contentType);
        }

        @Override
        public String publicUrl(String key) {
            return "https://storage.example.test/" + key;
        }

        @Override
        public Optional<byte[]> get(String key, long maxBytes) {
            return Optional.ofNullable(objects.get(key)).filter(b -> b.length <= maxBytes);
        }

        @Override
        public void delete(String key) {
            if (deleteFails) {
                throw new IllegalStateException("storage down");
            }
            objects.remove(key);
        }
    }

    @Autowired
    InquiryApi inquiries;

    @Autowired
    ContactAuthApi auth;

    @Autowired
    ContactApi contacts;

    @Autowired
    AttachmentApi attachments;

    @Autowired
    AttachmentService attachmentService;

    @Autowired
    ContactTokens tokens;

    @Autowired
    AttachmentRepository attachmentRepository;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    MemoryStorage storage;

    @Autowired
    SecretCipher cipher;

    @Autowired
    SysConfig config;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    org.springframework.context.ApplicationEventPublisher events;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    /** 每个用例自己安排员工；没安排就没有 B2B 员工（启动时的管理员有 *，不算）。 */
    @BeforeEach
    void noStaff() {
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE login_email LIKE 'b2b.%@staff.example.test'")
                .update();
        jdbc.sql("DELETE FROM b2b_assign_rule").update();
        storage.deleteFails = false;
    }

    // ---------------------------------------------------------------- 主流程

    @Test
    void anInquiryCreatesCompanyContactOpportunityAndSendsBothMails() throws Exception {
        Staff lead = staff(LEAD_ROLE);
        Staff sales = staff(SALES_ROLE);
        long category = category();
        String slug = listing(category, "PUBLISHED", "Enamel pins", "珐琅徽章");
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> b.slugs = List.of(slug)));
        assertThat(r.inquiryNo()).matches("IQ[0-9A-Z]{8,18}");
        assertThat(r.opportunityNo()).matches("OP[0-9A-Z]{8,18}");
        assertThat(inquiries.decoyInquiryNo()).matches("IQ[0-9A-Z]{8,18}").isNotEqualTo(r.inquiryNo());

        Map<String, Object> o = opportunity(r.opportunityNo());
        assertThat(o.get("status")).isEqualTo("NEW");
        assertThat(o.get("queue")).isEqualTo("SALES");
        assertThat(o.get("owner_id")).isEqualTo(sales.id());
        assertThat(o.get("category_id")).isEqualTo(category);
        assertThat(o.get("source")).isEqualTo("FORM");
        assertThat(o.get("market")).isEqualTo("United States");
        assertThat(events(r.opportunityNo())).containsExactlyInAnyOrder("ASSIGNED", "INQUIRY");

        // 采购商确认信：发件人 VoyageSeek、回信到 partners@、只有目录标题，没有提交者写的文字
        JsonNode mail = mailTo(email, "We received your inquiry");
        assertThat(mail.get("From").get("Address").asString()).endsWith("@voyageseekllc.com");
        assertThat(mail.get("ReplyTo").get(0).get("Address").asString()).isEqualTo("partners@voyageseekllc.com");
        String text = mail.get("Text").asString();
        assertThat(text).contains(r.inquiryNo()).contains("- Enamel pins (" + ref(slug) + ")");
        assertThat(text)
                .doesNotContain("SECRET-MESSAGE")
                .doesNotContain("SECRET-QTY")
                .doesNotContain("Jane")
                .doesNotContain("Acme");
        assertThat(mail.get("Subject").asString()).contains(r.inquiryNo());

        // 内部邮件只发负责人，不含联系方式与留言
        JsonNode staffMail = mailTo(sales.email(), r.opportunityNo());
        String staffText = staffMail.get("Text").asString();
        assertThat(staffText)
                .contains("批发采购")
                .contains("站点表单")
                .contains("珐琅徽章")
                .contains("https://admin.example.test/b2b/opportunities/" + r.opportunityNo())
                .doesNotContain(email)
                .doesNotContain("Jane")
                .doesNotContain("SECRET-MESSAGE");
        assertThat(mails(lead.email())).isEmpty();

        // 打开链接：联系人变 ACTIVE；第二次打不开
        String token = token(text, "");
        long contactId = contactIdOf(r.inquiryNo());
        assertThat(contacts.isActive(contactId)).isFalse();
        ContactSession s = auth.consume(token);
        assertThat(s.contactId()).isEqualTo(contactId);
        assertThat(s.displayName()).isEqualTo("Jane Buyer");
        assertThat(contacts.isActive(contactId)).isTrue();
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(token));
    }

    @Test
    void chineseInquiryGetsChineseMailAndLinkAndMentionsThatNothingWasSelected() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> b.language = "zh"));
        JsonNode mail = mailTo(email, "已收到您的询盘");
        assertThat(mail.get("Text").asString()).contains(r.inquiryNo()).contains("未选择商品");
        assertThat(auth.consume(token(mail.get("Text").asString(), "/zh")).language())
                .isEqualTo("zh");
    }

    @Test
    void personalDataIsStoredEncryptedAndEventsCarryNone() {
        String domain = "acme-" + uid() + ".com";
        String email = email(domain);
        InquiryReceipt r = inquiries.submit(form(email, b -> {
            b.phone = "+1 415 555 0199";
            b.productNote = "SECRET-PRODUCT";
        }));
        long contactId = contactIdOf(r.inquiryNo());
        Map<String, Object> c = row("SELECT * FROM b2b_contact WHERE id = ?", contactId);
        Map<String, Object> q = row("SELECT * FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo());
        assertThat(plain(c.get("email_cipher"))).isEqualTo(email);
        assertThat(plain(c.get("name_cipher"))).isEqualTo("Jane Buyer");
        assertThat(plain(c.get("phone_cipher"))).isEqualTo("+1 415 555 0199");
        assertThat(plain(q.get("message_cipher"))).isEqualTo("SECRET-MESSAGE");
        assertThat(plain(q.get("product_note_cipher"))).isEqualTo("SECRET-PRODUCT");
        assertThat(plain(q.get("quantity_note_cipher"))).isEqualTo("SECRET-QTY");
        String local = email.substring(0, email.indexOf('@'));
        for (Map<String, Object> row : List.of(c, q)) {
            row.forEach((k, v) -> {
                String raw = v instanceof byte[] b ? new String(b, StandardCharsets.ISO_8859_1) : String.valueOf(v);
                assertThat(raw)
                        .as(k)
                        .doesNotContain("SECRET-")
                        .doesNotContain(local)
                        .doesNotContain("Jane")
                        .doesNotContain("555 0199");
            });
        }
        // 事件发布登记与时间线里也没有
        List<String> published = jdbc.sql(
                        "SELECT SERIALIZED_EVENT FROM EVENT_PUBLICATION WHERE SERIALIZED_EVENT LIKE ?")
                .param("%" + r.inquiryNo() + "%")
                .query(String.class)
                .list();
        assertThat(published).isNotEmpty();
        for (String e : published) {
            assertThat(e)
                    .doesNotContain(local)
                    .doesNotContain("Jane")
                    .doesNotContain("SECRET-")
                    .doesNotContain("Acme");
        }
    }

    // ---------------------------------------------------------------- 幂等

    @Test
    void replayingTheSameRequestReturnsTheSameNumberAndSendsOneMail() throws Exception {
        String email = email("acme-" + uid() + ".com");
        SubmitInquiryCommand cmd = form(email, b -> {});
        InquiryReceipt first = inquiries.submit(cmd);
        assertThat(inquiries.submit(cmd)).isEqualTo(first);
        mailTo(email, "We received your inquiry");
        assertThat(countInquiries(contactIdOf(first.inquiryNo()))).isEqualTo(1);
        // 同一个键换了内容
        failsWith(
                CommonError.COMMON_IDEMPOTENCY_KEY_REUSED,
                () -> inquiries.submit(form(email, b -> {
                    b.requestId = cmd.requestId();
                    b.message = "something else";
                })));
        // 别人拿到同一个键也换不到询盘号
        failsWith(
                CommonError.COMMON_IDEMPOTENCY_KEY_REUSED,
                () -> inquiries.submit(form(email("other-" + uid() + ".com"), b -> b.requestId = cmd.requestId())));
        assertThat(mails(email)).hasSize(1);
    }

    @Test
    void concurrentDuplicatesCreateExactlyOneOfEverything() throws Exception {
        staff(SALES_ROLE);
        staff(SALES_ROLE);
        String domain = "acme-" + uid() + ".com";
        SubmitInquiryCommand cmd = form(email(domain), b -> {});
        long companies = count("SELECT COUNT(*) FROM b2b_company");
        long contactsBefore = count("SELECT COUNT(*) FROM b2b_contact");
        long opportunities = count("SELECT COUNT(*) FROM b2b_opportunity");
        List<InquiryReceipt> all = concurrently(8, i -> inquiries.submit(cmd));
        assertThat(new HashSet<>(all)).hasSize(1);
        assertThat(count("SELECT COUNT(*) FROM b2b_company")).isEqualTo(companies + 1);
        assertThat(count("SELECT COUNT(*) FROM b2b_contact")).isEqualTo(contactsBefore + 1);
        assertThat(count("SELECT COUNT(*) FROM b2b_opportunity")).isEqualTo(opportunities + 1);
    }

    @Test
    void concurrentInquiriesOfOneNewBuyerShareTheContact() throws Exception {
        String email = email("acme-" + uid() + ".com");
        List<InquiryReceipt> all = concurrently(6, i -> inquiries.submit(form(email, b -> {})));
        assertThat(new HashSet<>(all)).hasSize(6);
        Set<Long> ids = new HashSet<>();
        all.forEach(r -> ids.add(contactIdOf(r.inquiryNo())));
        assertThat(ids).hasSize(1);
    }

    // ---------------------------------------------------------------- 采购商与公司

    @Test
    void aThirdPartyUsingAVerifiedAddressChangesNothingAndTheMailGoesToThatAddress() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt first = inquiries.submit(form(email, b -> b.phone = "+1 415 555 0100"));
        auth.consume(token(mailTo(email, first.inquiryNo()).get("Text").asString(), ""));
        long contactId = contactIdOf(first.inquiryNo());
        ContactProfile before = contacts.profile(contactId);

        InquiryReceipt second = inquiries.submit(form(email.toUpperCase(java.util.Locale.ROOT), b -> {
            b.company = "Evil Corp";
            b.name = "Mallory";
            b.phone = "+1 900 555 0000";
            b.language = "zh";
        }));
        assertThat(contactIdOf(second.inquiryNo())).isEqualTo(contactId);
        assertThat(contacts.profile(contactId)).isEqualTo(before);
        Map<String, Object> q = row("SELECT * FROM b2b_inquiry WHERE inquiry_no = ?", second.inquiryNo());
        assertThat(plain(q.get("contact_diff_cipher")))
                .contains("Evil Corp")
                .contains("Mallory")
                .contains("900 555")
                .doesNotContain("email");
        // 同样的返回形状；确认信发到登记的邮箱
        assertThat(mailTo(email, second.inquiryNo()).get("Text").asString()).doesNotContain("Mallory");
        // 内容一致的询盘没有差异
        InquiryReceipt third = inquiries.submit(form(email, b -> b.phone = "+1 (415) 555-0100"));
        assertThat(row("SELECT * FROM b2b_inquiry WHERE inquiry_no = ?", third.inquiryNo())
                        .get("contact_diff_cipher"))
                .isNull();
    }

    @Test
    void anUnverifiedContactIsNotOverwrittenEither() {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt first = inquiries.submit(form(email, b -> {}));
        inquiries.submit(form(email, b -> b.name = "Mallory"));
        long id = contactIdOf(first.inquiryNo());
        assertThat(plain(row("SELECT * FROM b2b_contact WHERE id = ?", id).get("name_cipher")))
                .isEqualTo("Jane Buyer");
        assertThat(row("SELECT * FROM b2b_contact WHERE id = ?", id).get("status"))
                .isEqualTo("UNVERIFIED");
    }

    @Test
    void aSignedInBuyerKeepsTheInquiryEvenWithAnotherAddressInTheForm() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt first = inquiries.submit(form(email, b -> {}));
        long me = auth.consume(
                        token(mailTo(email, first.inquiryNo()).get("Text").asString(), ""))
                .contactId();
        String other = email("acme-" + uid() + ".com");
        InquiryReceipt second = inquiries.submit(form(other, b -> b.contactId = me));
        assertThat(contactIdOf(second.inquiryNo())).isEqualTo(me);
        // 本人登录后提交的与没登录、只填了邮箱的分得清
        assertThat(inquiries.myInquiry(me, second.inquiryNo()).submittedSignedIn())
                .isTrue();
        assertThat(inquiries.myInquiry(me, first.inquiryNo()).submittedSignedIn())
                .isFalse();
        assertThat(inquiryMeta(second.opportunityNo())).contains("\"signedIn\": \"true\"");
        assertThat(inquiryMeta(first.opportunityNo())).contains("\"signedIn\": \"false\"");
        mailTo(email, second.inquiryNo());
        assertThat(mails(other)).isEmpty();
        // 未验证的联系人 id 不算登录，按邮箱走
        InquiryReceipt third = inquiries.submit(form(email("acme-" + uid() + ".com"), b -> {}));
        long unverified = contactIdOf(third.inquiryNo());
        InquiryReceipt fourth = inquiries.submit(form(email("acme-" + uid() + ".com"), b -> b.contactId = unverified));
        assertThat(contactIdOf(fourth.inquiryNo())).isNotEqualTo(unverified);
        assertThat(row("SELECT submitted_signed_in FROM b2b_inquiry WHERE inquiry_no = ?", fourth.inquiryNo())
                        .get("submitted_signed_in"))
                .isEqualTo(0);
    }

    @Test
    void companiesAreSharedByNameAndDomainButNeverByFreeMail() throws Exception {
        String domain = "acme-" + uid() + ".com";
        List<InquiryReceipt> same = concurrently(
                4,
                i -> inquiries.submit(
                        form(email(domain), b -> b.company = i % 2 == 0 ? "Acme Gifts Inc." : "ACME GIFTS, LLC")));
        Set<Object> companyIds = new HashSet<>();
        same.forEach(r -> companyIds.add(companyOf(r)));
        assertThat(companyIds).hasSize(1);
        assertThat(companyOf(inquiries.submit(form(email(domain), b -> b.company = "Other Name"))))
                .isNotIn(companyIds);
        InquiryReceipt a = inquiries.submit(form(uid() + "@gmail.com", b -> b.company = "Acme Gifts"));
        InquiryReceipt b = inquiries.submit(form(uid() + "@gmail.com", x -> x.company = "Acme Gifts"));
        assertThat(companyOf(a)).isNotEqualTo(companyOf(b));
        assertThat(row("SELECT * FROM b2b_company WHERE id = ?", companyOf(a)).get("dedup_key"))
                .isNull();
    }

    @Test
    void profileUpdateNeverRenamesAColleaguesCompany() throws Exception {
        String domain = "acme-" + uid() + ".com";
        String e1 = email(domain);
        String e2 = email(domain);
        long c1 = verified(e1);
        long c2 = verified(e2);
        ContactProfile p =
                contacts.update(new UpdateContactCommand(c1, "Jane B.", null, "Renamed Trading", "Canada", "zh"));
        assertThat(p).isEqualTo(contacts.profile(c1));
        assertThat(p.company()).isEqualTo("Renamed Trading");
        assertThat(p.email()).isEqualTo(e1);
        assertThat(p.phone()).isNull();
        assertThat(contacts.profile(c2).company()).isEqualTo("Acme Gifts");
        // 现在各自一家：只有本人的公司直接改名，不再多出一家
        long companies = count("SELECT COUNT(*) FROM b2b_company");
        assertThat(contacts.update(new UpdateContactCommand(c1, "Jane B.", "1", "Renamed Trading Group", null, "en"))
                        .company())
                .isEqualTo("Renamed Trading Group");
        assertThat(count("SELECT COUNT(*) FROM b2b_company")).isEqualTo(companies);
        failsWith(B2bError.B2B_NOT_FOUND, () -> contacts.profile(1L));
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> contacts.update(new UpdateContactCommand(c1, " ", null, "X", null, "en")));
    }

    // ---------------------------------------------------------------- 商品

    @Test
    void onlyPublishedListingsCountAndTitlesComeFromTheDatabase() throws Exception {
        long category = category();
        String a = listing(category, "PUBLISHED", "Alpha", "甲");
        String b = listing(category, "PUBLISHED", "Beta", "乙");
        String draft = listing(category, "DRAFT", "Draft", "草稿");
        String email = email("acme-" + uid() + ".com");
        long me = verified(email);
        InquiryReceipt r = inquiries.submit(form(email, x -> {
            x.slugs = List.of(b, draft, a, b, "no-such-" + uid(), "<script>");
            x.productNote = "See note";
        }));
        MyInquiry mine = inquiries.myInquiry(me, r.inquiryNo());
        assertThat(mine.items()).extracting(InquiryApi.InquiryItem::slug).containsExactly(b, a);
        assertThat(mine.items().getFirst().title().zh()).isEqualTo("乙");
        assertThat(mine.items().getFirst().refNo()).isEqualTo(ref(b));
        assertThat(mine.productNote()).startsWith("See note").contains(draft).doesNotContain("<script>");
        // 之后改标题不影响快照
        jdbc.sql("UPDATE b2b_listing SET content = JSON_SET(content, '$.title.zh', '新标题') WHERE slug = ?")
                .param(b)
                .update();
        assertThat(inquiries
                        .myInquiry(me, r.inquiryNo())
                        .items()
                        .getFirst()
                        .title()
                        .zh())
                .isEqualTo("乙");
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 31; i++) {
            many.add("p-" + i);
        }
        failsWith(CommonError.COMMON_INVALID_ARGUMENT, () -> inquiries.submit(form(email, x -> x.slugs = many)));
    }

    @Test
    void invalidSubmissionsAreRejectedByField() {
        String email = email("acme-" + uid() + ".com");
        List<UnaryOperator<Draft>> bad = List.of(
                d -> d.with(x -> x.company = " "),
                d -> d.with(x -> x.name = "x".repeat(81)),
                d -> d.with(x -> x.message = ""),
                d -> d.with(x -> x.market = null),
                d -> d.with(x -> x.language = "fr"),
                d -> d.with(x -> x.consent = null),
                d -> d.with(x -> x.type = null),
                d -> d.with(x -> x.requestId = "short"),
                d -> d.with(x -> x.email = "a@b.com, c@d.com"));
        for (UnaryOperator<Draft> change : bad) {
            SubmitInquiryCommand cmd = change.apply(new Draft(email)).command();
            failsWith(CommonError.COMMON_INVALID_ARGUMENT, () -> inquiries.submit(cmd));
        }
        // 聊天的联系方式卡片没有留言
        assertThat(inquiries.submit(new Draft(email)
                        .with(x -> {
                            x.source = InquirySource.CHAT;
                            x.message = null;
                        })
                        .command()))
                .isNotNull();
    }

    @Test
    void sourcePageKeepsOnlyThePathAndUtmOnlyKnownKeys() {
        InquiryReceipt r = inquiries.submit(form(email("acme-" + uid() + ".com"), b -> {
            b.sourcePage = "/zh/products/pins?email=jane@acme.com#t=abc";
            b.utm = Map.of("source", "google", "campaign", "fall", "evil", "x");
        }));
        Map<String, Object> q = row("SELECT * FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo());
        assertThat(q.get("source_page")).isEqualTo("/zh/products/pins");
        for (String[] c : new String[][] {
            {"/a?x=1\nemail=jane@acme.com", "/a"},
            {"https://site.example.test/a", null},
            {"//evil.example/a", null},
            {"/\\evil.example", null},
            {"javascript:alert(1)", null}
        }) {
            InquiryReceipt s = inquiries.submit(form(email("acme-" + uid() + ".com"), b -> b.sourcePage = c[0]));
            assertThat(row("SELECT source_page FROM b2b_inquiry WHERE inquiry_no = ?", s.inquiryNo())
                            .get("source_page"))
                    .isEqualTo(c[1]);
        }
        assertThat(String.valueOf(q.get("utm")))
                .contains("google")
                .contains("fall")
                .doesNotContain("evil");
    }

    // ---------------------------------------------------------------- 分派

    @Test
    void ownersAreAssignedByRuleThenRotationThenLeadThenNobody() throws Exception {
        long category = category();
        String slug = listing(category, "PUBLISHED", "Assign", "分派");
        // 没有 B2B 员工：只有超级管理员（有 *），不派给他
        InquiryReceipt nobody = inquiries.submit(form(email("acme-" + uid() + ".com"), b -> b.slugs = List.of(slug)));
        assertThat(opportunity(nobody.opportunityNo()).get("owner_id")).isNull();
        // 连主管都没有：发运营邮箱
        mailTo(OPS, nobody.opportunityNo());
        // 只有主管（另有一个同时是超级管理员的主管、一个应急账号、一个停用的业务员，都不算）
        Staff lead = staff(LEAD_ROLE);
        staff(LEAD_ROLE, ADMIN_ROLE);
        Staff breakGlass = staff(SALES_ROLE);
        jdbc.sql("UPDATE admin_account SET break_glass = 1 WHERE id = ?")
                .param(breakGlass.id())
                .update();
        Staff disabled = staff(SALES_ROLE);
        accounts.disable(disabled.id(), 1L);
        assertThat(ownerOfNew(slug)).isEqualTo(lead.id());
        // 有业务员后轮转业务员
        Staff s1 = staff(SALES_ROLE);
        Staff s2 = staff(SALES_ROLE);
        List<Object> owners = List.of(ownerOfNew(slug), ownerOfNew(slug), ownerOfNew(slug), ownerOfNew(slug));
        assertThat(owners).containsExactly(s1.id(), s2.id(), s1.id(), s2.id());
        // 类目规则优先；没选商品的不适用
        rule(category, lead.id());
        assertThat(ownerOfNew(slug)).isEqualTo(lead.id());
        assertThat(ownerOfNew(null)).isEqualTo(s1.id());
        // 规则指定的人停用了：落到轮转
        rule(category, disabled.id());
        assertThat(ownerOfNew(slug)).isEqualTo(s2.id());
        jdbc.sql("UPDATE admin_account SET break_glass = 0 WHERE id = ?")
                .param(breakGlass.id())
                .update();
    }

    @Test
    void concurrentInquiriesNeverGoToTheSamePerson() throws Exception {
        Staff s1 = staff(SALES_ROLE);
        Staff s2 = staff(SALES_ROLE);
        Staff s3 = staff(SALES_ROLE);
        for (int round = 0; round < 5; round++) {
            List<InquiryReceipt> two =
                    concurrently(2, i -> inquiries.submit(form(email("acme-" + uid() + ".com"), b -> {})));
            Object a = opportunity(two.get(0).opportunityNo()).get("owner_id");
            Object b = opportunity(two.get(1).opportunityNo()).get("owner_id");
            assertThat(a).isNotEqualTo(b);
            assertThat(List.of(a, b)).isSubsetOf(s1.id(), s2.id(), s3.id());
        }
        // 更多并发也是均分
        List<InquiryReceipt> nine =
                concurrently(9, i -> inquiries.submit(form(email("acme-" + uid() + ".com"), b -> {})));
        Map<Object, Integer> counts = new java.util.HashMap<>();
        nine.forEach(r -> counts.merge(opportunity(r.opportunityNo()).get("owner_id"), 1, Integer::sum));
        assertThat(counts.values()).containsExactly(3, 3, 3);
    }

    @Test
    void supplierAndOtherInquiriesGoToTheirOwnQueueUnassigned() throws Exception {
        Staff lead = staff(LEAD_ROLE);
        Staff lead2 = staff(LEAD_ROLE);
        Staff sales = staff(SALES_ROLE);
        for (InquiryType t : List.of(InquiryType.SUPPLIER_BRAND, InquiryType.OTHER)) {
            InquiryReceipt r = inquiries.submit(form(email("acme-" + uid() + ".com"), b -> b.type = t));
            Map<String, Object> o = opportunity(r.opportunityNo());
            assertThat(o.get("queue")).isEqualTo("OTHER");
            assertThat(o.get("owner_id")).isNull();
            mailTo(lead.email(), r.opportunityNo());
            mailTo(lead2.email(), r.opportunityNo());
        }
        assertThat(mails(sales.email())).isEmpty();
    }

    // ---------------------------------------------------------------- 会话并入

    @Test
    void aFormFromTheSameChatWithinADayJoinsTheOpportunity() {
        long chat = System.nanoTime();
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt card = inquiries.submit(chat(email, chat));
        InquiryReceipt formed = inquiries.submit(form(email, b -> b.chatSessionId = chat));
        assertThat(formed.opportunityNo()).isEqualTo(card.opportunityNo());
        assertThat(formed.inquiryNo()).isNotEqualTo(card.inquiryNo());
        assertThat(events(card.opportunityNo())).containsExactly("INQUIRY", "INQUIRY");
        // 超过 24 小时：表单另建且不占用会话；聊天卡片仍并入（一个会话最多一条）
        jdbc.sql("UPDATE b2b_opportunity SET created_at = created_at - INTERVAL 25 HOUR WHERE opportunity_no = ?")
                .param(card.opportunityNo())
                .update();
        InquiryReceipt later = inquiries.submit(form(email, b -> b.chatSessionId = chat));
        assertThat(later.opportunityNo()).isNotEqualTo(card.opportunityNo());
        assertThat(opportunity(later.opportunityNo()).get("chat_session_id")).isNull();
        assertThat(inquiries.submit(chat(email, chat)).opportunityNo()).isEqualTo(card.opportunityNo());
    }

    @Test
    void closedOrMergedOpportunitiesAreHandled() {
        long chat = System.nanoTime();
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt card = inquiries.submit(chat(email, chat));
        InquiryReceipt kept = inquiries.submit(form(email, b -> {}));
        jdbc.sql("UPDATE b2b_opportunity SET merged_into = ?, status = 'INVALID' WHERE opportunity_no = ?")
                .params(opportunity(kept.opportunityNo()).get("id"), card.opportunityNo())
                .update();
        // 跟到保留的一条
        assertThat(inquiries.submit(chat(email, chat)).opportunityNo()).isEqualTo(kept.opportunityNo());
        // 保留的那条也关闭了：另建，新的不占会话号
        jdbc.sql("UPDATE b2b_opportunity SET status = 'LOST' WHERE opportunity_no = ?")
                .param(kept.opportunityNo())
                .update();
        InquiryReceipt fresh = inquiries.submit(chat(email, chat));
        assertThat(fresh.opportunityNo()).isNotIn(card.opportunityNo(), kept.opportunityNo());
        assertThat(opportunity(fresh.opportunityNo()).get("chat_session_id")).isNull();
        // 会话原来的那条关着，后来另建的还开着：并进它，不再越建越多
        assertThat(inquiries.submit(chat(email, chat)).opportunityNo()).isEqualTo(fresh.opportunityNo());
        assertThat(inquiries.submit(form(email, b -> b.chatSessionId = chat)).opportunityNo())
                .isEqualTo(fresh.opportunityNo());
    }

    @Test
    void concurrentSubmissionsAfterTheChatWasClosedMakeOneNewOpportunity() throws Exception {
        staff(SALES_ROLE);
        long chat = System.nanoTime();
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt card = inquiries.submit(chat(email, chat));
        jdbc.sql("UPDATE b2b_opportunity SET status = 'LOST' WHERE opportunity_no = ?")
                .param(card.opportunityNo())
                .update();
        List<InquiryReceipt> all = concurrently(
                6, i -> inquiries.submit(i % 2 == 0 ? chat(email, chat) : form(email, b -> b.chatSessionId = chat)));
        assertThat(all.stream().map(InquiryReceipt::opportunityNo).distinct()).hasSize(1);
        assertThat(all.getFirst().opportunityNo()).isNotEqualTo(card.opportunityNo());
    }

    @Test
    void aSalesInquiryJoiningAnOtherOpportunityMovesItToSales() throws Exception {
        Staff lead = staff(LEAD_ROLE);
        Staff sales = staff(SALES_ROLE);
        long category = category();
        String slug = listing(category, "PUBLISHED", "Moved", "升级");
        long chat = System.nanoTime();
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt other = inquiries.submit(new Draft(email)
                .with(d -> {
                    d.source = InquirySource.CHAT;
                    d.message = null;
                    d.type = InquiryType.OTHER;
                    d.chatSessionId = chat;
                })
                .command());
        mailTo(lead.email(), other.opportunityNo());
        InquiryReceipt wholesale = inquiries.submit(form(email, b -> {
            b.chatSessionId = chat;
            b.slugs = List.of(slug);
        }));
        assertThat(wholesale.opportunityNo()).isEqualTo(other.opportunityNo());
        Map<String, Object> o = opportunity(other.opportunityNo());
        assertThat(o.get("queue")).isEqualTo("SALES");
        assertThat(o.get("type")).isEqualTo("WHOLESALE");
        assertThat(o.get("owner_id")).isEqualTo(sales.id());
        assertThat(o.get("category_id")).isEqualTo(category);
        assertThat(events(other.opportunityNo())).containsExactlyInAnyOrder("INQUIRY", "QUEUE", "ASSIGNED", "INQUIRY");
        assertThat(mailTo(sales.email(), other.opportunityNo()).get("Text").asString())
                .contains("批发采购");
        // 反过来：其他类并进 SALES 不降
        inquiries.submit(form(email, b -> {
            b.chatSessionId = chat;
            b.type = InquiryType.OTHER;
        }));
        assertThat(opportunity(other.opportunityNo()).get("queue")).isEqualTo("SALES");
    }

    // ---------------------------------------------------------------- 发信上限

    /** 升队列的信与新商机信合计：反复用“其他 → 批发”刷不出更多邮件。 */
    @Test
    void movingToSalesCountsTowardsTheSameLimit() throws Exception {
        Staff lead = staff(LEAD_ROLE);
        String email = email("acme-" + uid() + ".com");
        List<InquiryReceipt> all = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            long chat = System.nanoTime();
            all.add(inquiries.submit(new Draft(email)
                    .with(d -> {
                        d.source = InquirySource.CHAT;
                        d.message = null;
                        d.type = InquiryType.OTHER;
                        d.chatSessionId = chat;
                    })
                    .command()));
            inquiries.submit(form(email, b -> b.chatSessionId = chat));
        }
        long contactId = contactIdOf(all.getFirst().inquiryNo());
        // 7 条新商机 + 7 次升队列 = 14，前 10 封发出，其余 4 次落在最后两条商机上、每条只记一笔
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(mailsAbout(lead.email(), all)).hasSize(OpportunityMailListener.MAILS_PER_CONTACT_A_DAY);
            assertThat(count(
                            "SELECT COUNT(*) FROM b2b_opportunity_event e JOIN b2b_opportunity o ON o.id = e.opportunity_id"
                                    + " WHERE o.contact_id = " + contactId
                                    + " AND e.type = 'EMAIL' AND e.ref_id = o.id"))
                    .isEqualTo(2);
        });
    }

    /** 第 10 封是升队列的信、下一条商机在同一毫秒建成：排在它后面的不算进它的次数（原来放宽 1 毫秒，会少发一封）。 */
    @Test
    void anOpportunityCreatedRightAfterTheTenthMailDoesNotTakeItsPlace() throws Exception {
        Staff lead = staff(LEAD_ROLE);
        String email = email("acme-" + uid() + ".com");
        List<InquiryReceipt> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            long chat = System.nanoTime();
            all.add(inquiries.submit(otherChat(email, chat)));
            inquiries.submit(form(email, b -> b.chatSessionId = chat));
        }
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(mailsAbout(lead.email(), all))
                        .hasSize(OpportunityMailListener.MAILS_PER_CONTACT_A_DAY));
        InquiryReceipt tenth = all.getLast();
        InquiryReceipt next = inquiries.submit(otherChat(email, System.nanoTime()));
        Map<String, Object> moved = row(
                "SELECT e.created_at FROM b2b_opportunity_event e JOIN b2b_opportunity o ON o.id = e.opportunity_id"
                        + " WHERE o.opportunity_no = ? AND e.type = 'QUEUE'",
                tenth.opportunityNo());
        java.time.LocalDateTime at = (java.time.LocalDateTime) moved.get("created_at");
        jdbc.sql("UPDATE b2b_opportunity SET created_at = ? WHERE opportunity_no = ?")
                .params(at, next.opportunityNo())
                .update();

        // 补投第 10 封对应的事件：信不会重发，但不能被记成超限
        OpportunityMovedToSales event = new OpportunityMovedToSales(
                DomainEvent.newEventId(),
                tenth.opportunityNo(),
                at.toInstant(java.time.ZoneOffset.UTC),
                "WHOLESALE",
                null,
                B2bIdentity.CODE);
        new TransactionTemplate(txManager).executeWithoutResult(s -> events.publishEvent(event));
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(count("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE SERIALIZED_EVENT"
                                + " LIKE '%" + event.eventId() + "%' AND COMPLETION_DATE IS NULL"))
                        .isZero());
        assertThat(count(
                        "SELECT COUNT(*) FROM b2b_opportunity_event e JOIN b2b_opportunity o ON o.id = e.opportunity_id"
                                + " WHERE o.opportunity_no = '" + tenth.opportunityNo() + "' AND e.type = 'EMAIL'"
                                + " AND e.ref_id = o.id"))
                .isZero();
    }

    private SubmitInquiryCommand otherChat(String email, long chat) {
        return new Draft(email)
                .with(d -> {
                    d.source = InquirySource.CHAT;
                    d.message = null;
                    d.type = InquiryType.OTHER;
                    d.chatSessionId = chat;
                })
                .command();
    }

    /** 后台手工建的不算本人登录提交，哪怕带了联系人 id。 */
    @Test
    void manualInquiriesAreNeverMarkedAsSignedIn() throws Exception {
        String email = email("acme-" + uid() + ".com");
        long me = verified(email);
        InquiryReceipt r = inquiries.submit(form(email, b -> {
            b.source = InquirySource.MANUAL;
            b.contactId = me;
        }));
        assertThat(contactIdOf(r.inquiryNo())).isEqualTo(me);
        assertThat(inquiries.myInquiry(me, r.inquiryNo()).submittedSignedIn()).isFalse();
    }

    @Test
    void repeatedInquiriesOfOneAddressSendAFewMailsButAreAllKept() throws Exception {
        Staff sales = staff(SALES_ROLE);
        String email = email("acme-" + uid() + ".com");
        List<InquiryReceipt> all = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            all.add(inquiries.submit(form(email, b -> {})));
        }
        long contactId = contactIdOf(all.getFirst().inquiryNo());
        assertThat(countInquiries(contactId)).isEqualTo(12);
        await().atMost(WAIT)
                .untilAsserted(
                        () -> assertThat(count("SELECT COUNT(*) FROM b2b_opportunity_event e JOIN b2b_opportunity o"
                                        + " ON o.id = e.opportunity_id WHERE o.contact_id = " + contactId
                                        + " AND e.type = 'EMAIL'"))
                                .isEqualTo(7 + 2));
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(mails(email)).hasSize(ContactTokens.CONFIRMS_PER_DAY);
            assertThat(mailsAbout(sales.email(), all)).hasSize(OpportunityMailListener.MAILS_PER_CONTACT_A_DAY);
        });
        assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contactId))
                .isEqualTo(ContactTokens.CONFIRMS_PER_DAY);
        // 上限只管确认信：本人仍可要登录链接
        auth.requestLink(email, "en", "203.0.113.9");
        mailTo(email, "Your VoyageSeek sign-in link");
    }

    @Test
    void redeliveryReusesTheConfirmLinkInsteadOfIssuingMore() {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        long contactId = contactIdOf(r.inquiryNo());
        long inquiryId = ((Number) row("SELECT id FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo())
                        .get("id"))
                .longValue();
        String first = tokens.issueConfirm(contactId, inquiryId, tokens.now())
                .orElseThrow()
                .token();
        for (int i = 0; i < 10; i++) {
            assertThat(tokens.issueConfirm(contactId, inquiryId, tokens.now())
                            .orElseThrow()
                            .token())
                    .isEqualTo(first);
        }
        assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contactId)).isEqualTo(1);
        // 用过的不会因为补投又能用
        auth.consume(first);
        tokens.issueConfirm(contactId, inquiryId, tokens.now());
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(first));

        // 没用过的：首次签发 24 小时内补投才延长；询盘超过 7 天、令牌行已清理的不再重插
        String email2 = email("acme-" + uid() + ".com");
        InquiryReceipt r2 = inquiries.submit(form(email2, b -> {}));
        long contact2 = contactIdOf(r2.inquiryNo());
        long inquiry2 = ((Number) row("SELECT id FROM b2b_inquiry WHERE inquiry_no = ?", r2.inquiryNo())
                        .get("id"))
                .longValue();
        String token2 = tokens.issueConfirm(contact2, inquiry2, tokens.now())
                .orElseThrow()
                .token();
        jdbc.sql("UPDATE b2b_contact_token SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE,"
                        + " created_at = UTC_TIMESTAMP(3) - INTERVAL 23 HOUR WHERE contact_id = ?")
                .param(contact2)
                .update();
        tokens.issueConfirm(contact2, inquiry2, tokens.now());
        assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contact2 + " AND expires_at > UTC_TIMESTAMP(3)"))
                .isEqualTo(1);
        jdbc.sql("UPDATE b2b_contact_token SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE,"
                        + " created_at = UTC_TIMESTAMP(3) - INTERVAL 25 HOUR WHERE contact_id = ?")
                .param(contact2)
                .update();
        tokens.issueConfirm(contact2, inquiry2, tokens.now());
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(token2));
        jdbc.sql("DELETE FROM b2b_contact_token WHERE contact_id = ?")
                .param(contact2)
                .update();
        assertThat(tokens.issueConfirm(contact2, inquiry2, tokens.now().minusDays(8)))
                .isEmpty();
        assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contact2)).isZero();
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(token2));
    }

    // ---------------------------------------------------------------- 并发：加锁顺序

    /** 登录、要链接、提交询盘同时打在一个联系人上：不死锁，每个都成功。 */
    @Test
    void signingInRequestingLinksAndSubmittingAtOnceNeverDeadlock() throws Exception {
        for (int round = 0; round < 5; round++) {
            String email = email("acme-" + uid() + ".com");
            InquiryReceipt r = inquiries.submit(form(email, b -> {}));
            long contactId = contactIdOf(r.inquiryNo());
            long inquiryId = ((Number) row("SELECT id FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo())
                            .get("id"))
                    .longValue();
            String token = tokens.issueConfirm(contactId, inquiryId, tokens.now())
                    .orElseThrow()
                    .token();
            concurrently(8, i -> switch (i % 4) {
                case 0 -> i == 0 ? auth.consume(token) : tokens.issueLogin(contactId);
                case 1 -> tokens.issueConfirm(contactId, inquiryId, tokens.now());
                case 2 -> inquiries.submit(form(email, b -> {}));
                default -> tokens.issueLogin(contactId);
            });
            assertThat(contacts.isActive(contactId)).isTrue();
            assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contactId + " AND purpose = 'LOGIN'"))
                    .isEqualTo(1);
        }
    }

    /** 改公司名与同事加入同一公司：要么同事加入之前改完（同事另成一家），要么改名的人自己走；同事的公司名永远是他填的那个。 */
    @Test
    void renamingACompanyWhileAColleagueJoinsNeverRenamesTheColleague() throws Exception {
        for (int round = 0; round < 6; round++) {
            String domain = "acme-" + uid() + ".com";
            long c1 = verified(email(domain));
            List<Object> out = concurrently(2, i -> {
                if (i == 0) {
                    try {
                        return contacts.update(
                                new UpdateContactCommand(c1, "Jane", null, "Renamed Trading", null, "en"));
                    } catch (BizException e) {
                        assertThat(e.code()).isEqualTo(B2bError.B2B_CONFLICT.code());
                        return e;
                    }
                }
                return inquiries.submit(form(email(domain), b -> {}));
            });
            Object colleague = companyOf((InquiryReceipt) out.get(1));
            assertThat(row("SELECT name FROM b2b_company WHERE id = ?", colleague)
                            .get("name"))
                    .isEqualTo("Acme Gifts");
        }
    }

    /** 引用附件与清理同时：要么引用成功（对象还在），要么提交被拒（行与对象都没了），没有引用到空对象的。 */
    @Test
    void bindingAnUploadWhileItIsPurgedNeverLeavesADanglingReference() throws Exception {
        String email = email("acme-" + uid() + ".com");
        for (int round = 0; round < 6; round++) {
            UploadReceipt up = attachments.upload("a.pdf", pdf(), null);
            Map<String, Object> a = row("SELECT * FROM b2b_attachment ORDER BY id DESC LIMIT 1");
            long id = ((Number) a.get("id")).longValue();
            // 临界：清理看它已过期，提交看它还没过期
            AttachmentRepository repo = attachmentRepository;
            List<Object> out = concurrently(2, i -> {
                if (i == 0) {
                    int claimed = repo.claimPurge(id, java.time.LocalDateTime.now(java.time.ZoneOffset.UTC));
                    if (claimed > 0) {
                        storage.delete(String.valueOf(a.get("object_key")));
                        repo.deletePurged(id);
                    }
                    return claimed;
                }
                try {
                    return inquiries.submit(form(email, b -> b.uploads = List.of(up.uploadToken())));
                } catch (BizException e) {
                    assertThat(e.code()).isEqualTo(B2bError.B2B_UPLOAD_INVALID.code());
                    return e;
                }
            });
            boolean bound = out.get(1) instanceof InquiryReceipt;
            assertThat(out.get(0)).isEqualTo(bound ? 0 : 1);
            assertThat(storage.objects.containsKey(String.valueOf(a.get("object_key"))))
                    .isEqualTo(bound);
        }
    }

    @Test
    void concurrentCardsOfOneChatMakeOneOpportunity() throws Exception {
        staff(SALES_ROLE);
        long chat = System.nanoTime();
        String email = email("acme-" + uid() + ".com");
        List<InquiryReceipt> all = concurrently(
                6, i -> inquiries.submit(i % 2 == 0 ? chat(email, chat) : form(email, b -> b.chatSessionId = chat)));
        assertThat(all.stream().map(InquiryReceipt::opportunityNo).distinct()).hasSize(1);
        assertThat(all.stream().map(InquiryReceipt::inquiryNo).distinct()).hasSize(6);
    }

    // ---------------------------------------------------------------- 邮件链接

    @Test
    void aLoginLinkIsSentOnlyToKnownBuyersAndAtMostOncePerMinute() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        mailTo(email, r.inquiryNo());
        String unknown = email("unknown-" + uid() + ".com");
        int known = auth.requestLink("  " + email.toUpperCase(java.util.Locale.ROOT) + " ", "zh", "203.0.113.9");
        assertThat(auth.requestLink(unknown, "zh", "203.0.113.9"))
                .isEqualTo(known)
                .isEqualTo(60);
        JsonNode mail = mailTo(email, "登录链接");
        assertThat(mail.get("ReplyTo").get(0).get("Address").asString()).isEqualTo("partners@voyageseekllc.com");
        // 冷却：并发再要几次都不再签发
        concurrently(5, i -> auth.requestLink(email, "en", "203.0.113.9"));
        long contactId = contactIdOf(r.inquiryNo());
        assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contactId + " AND purpose = 'LOGIN'"))
                .isEqualTo(1);
        assertThat(auth.consume(token(mail.get("Text").asString(), "/zh")).contactId())
                .isEqualTo(contactId);
        // 冷却过后可以再要
        jdbc.sql("UPDATE b2b_contact_token SET created_at = created_at - INTERVAL 61 SECOND WHERE contact_id = ?")
                .param(contactId)
                .update();
        auth.requestLink(email, "en", "203.0.113.9");
        mailTo(email, "Your VoyageSeek sign-in link");
        assertThat(mails(unknown)).isEmpty();
        failsWith(CommonError.COMMON_INVALID_ARGUMENT, () -> auth.requestLink("nope", "en", "203.0.113.9"));
    }

    /** 联系人行被别的事务锁着时 requestLink 也立刻返回：查、签、发都不在请求线程里，耗时与邮箱是否登记无关。 */
    @Test
    void requestingALinkNeverWaitsForTheLookup() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        long contactId = contactIdOf(r.inquiryNo());
        new TransactionTemplate(txManager).executeWithoutResult(st -> {
            jdbc.sql("SELECT id FROM b2b_contact WHERE id = ? FOR UPDATE")
                    .param(contactId)
                    .query(Long.class)
                    .single();
            try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
                Future<Integer> f = pool.submit(() -> auth.requestLink(email, "en", "203.0.113.9"));
                assertThat(f.get(10, TimeUnit.SECONDS)).isEqualTo(60);
            } catch (InterruptedException | ExecutionException | TimeoutException e) {
                throw new AssertionError(e);
            }
            assertThat(jdbcCount("b2b_contact_token", "contact_id = " + contactId + " AND purpose = 'LOGIN'"))
                    .isZero();
        });
        mailTo(email, "Your VoyageSeek sign-in link");
    }

    @Test
    void expiredAndForgedLinksFail() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        String token = token(mailTo(email, r.inquiryNo()).get("Text").asString(), "");
        // 库里没有令牌原文
        assertThat(jdbcCount("b2b_contact_token", "token_hash LIKE '%" + token.substring(0, 20) + "%'"))
                .isZero();
        jdbc.sql("UPDATE b2b_contact_token SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE contact_id = ?")
                .param(contactIdOf(r.inquiryNo()))
                .update();
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(token));
        for (String bad : new String[] {null, "", "x", "y".repeat(500), token + "x"}) {
            failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(bad));
        }
        assertThat(contacts.isActive(contactIdOf(r.inquiryNo()))).isFalse();
    }

    @Test
    void aLinkOpenedManyTimesAtOnceSignsInOnce() throws Exception {
        String email = email("acme-" + uid() + ".com");
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        String token = token(mailTo(email, r.inquiryNo()).get("Text").asString(), "");
        List<Boolean> ok = concurrently(8, i -> {
            try {
                auth.consume(token);
                return true;
            } catch (BizException e) {
                assertThat(e.errorCode()).isEqualTo(B2bError.B2B_LINK_INVALID);
                return false;
            }
        });
        assertThat(ok).containsOnlyOnce(true);
    }

    @Test
    void anAnonymizedContactCannotSignInAndTheAddressStartsOver() throws Exception {
        String email = email("acme-" + uid() + ".com");
        long id = verified(email);
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        String token = token(mailTo(email, r.inquiryNo()).get("Text").asString(), "");
        jdbc.sql(
                        "UPDATE b2b_contact SET status = 'ANONYMIZED', email_hash = NULL, email_cipher = NULL, name_cipher = NULL"
                                + " WHERE id = ?")
                .param(id)
                .update();
        assertThat(contacts.isActive(id)).isFalse();
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(token));
        failsWith(B2bError.B2B_NOT_FOUND, () -> contacts.profile(id));
        InquiryReceipt again = inquiries.submit(form(email, b -> b.contactId = id));
        assertThat(contactIdOf(again.inquiryNo())).isNotEqualTo(id);
    }

    // ---------------------------------------------------------------- 附件

    @Test
    void attachmentsAreStoredPrivatelyAndBoundOnce() throws Exception {
        UploadReceipt up = attachments.upload("图稿.pdf", pdf(), "203.0.113.20");
        assertThat(up.fileName()).isEqualTo("图稿.pdf");
        assertThat(up.size()).isEqualTo(pdf().length);
        Map<String, Object> a = row("SELECT * FROM b2b_attachment ORDER BY id DESC LIMIT 1");
        String key = String.valueOf(a.get("object_key"));
        assertThat(key).startsWith("b2b/attachment/").endsWith(".pdf").doesNotContain("图稿");
        assertThat(ObjectStorage.PUBLIC_PREFIXES).noneMatch(key::startsWith);
        assertThat(storage.types.get(key)).isEqualTo("application/pdf");
        assertThat(plain(a.get("file_name_cipher"))).isEqualTo("图稿.pdf");
        assertThat(String.valueOf(a.get("upload_token_hash"))).isNotEqualTo(up.uploadToken());
        long attachmentId = ((Number) a.get("id")).longValue();
        // 没被引用之前后台也读不到
        failsWith(B2bError.B2B_NOT_FOUND, () -> attachments.read(attachmentId, 1L));

        String email = email("acme-" + uid() + ".com");
        long me = verified(email);
        InquiryReceipt r = inquiries.submit(form(email, b -> b.uploads = List.of(up.uploadToken())));
        AttachmentContent c = attachments.read(attachmentId, 1L);
        assertThat(c.bytes()).isEqualTo(pdf());
        assertThat(c.opportunityNo()).isEqualTo(r.opportunityNo());
        assertThat(c.contentType()).isEqualTo("application/pdf");
        assertThat(inquiries.myInquiry(me, r.inquiryNo()).attachments())
                .extracting(InquiryApi.InquiryAttachment::fileName)
                .containsExactly("图稿.pdf");
        assertThat(row("SELECT * FROM b2b_attachment WHERE id = ?", attachmentId)
                        .get("ip_hash"))
                .isNull();
        // 引用过的令牌不能再用，整个提交不落库
        long before = countInquiries(me);
        failsWith(
                B2bError.B2B_UPLOAD_INVALID,
                () -> inquiries.submit(form(email, b -> b.uploads = List.of(up.uploadToken()))));
        failsWith(
                B2bError.B2B_UPLOAD_INVALID,
                () -> inquiries.submit(form(email, b -> b.uploads = List.of("not-a-token"))));
        assertThat(countInquiries(me)).isEqualTo(before);
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> inquiries.submit(form(email, b -> b.uploads = List.of("1", "2", "3", "4", "5", "6"))));
    }

    @Test
    void disguisedOversizedAndExcessiveUploadsAreRejected() {
        int before = storage.objects.size();
        failsWith(
                B2bError.B2B_UPLOAD_TYPE,
                () -> attachments.upload("a.pdf", "MZ this is an exe".getBytes(), "203.0.113.21"));
        failsWith(B2bError.B2B_UPLOAD_TYPE, () -> attachments.upload("a.exe", pdf(), "203.0.113.21"));
        failsWith(B2bError.B2B_UPLOAD_TYPE, () -> attachments.upload("a.pdf", new byte[0], "203.0.113.21"));
        failsWith(B2bError.B2B_UPLOAD_TYPE, () -> attachments.upload("a.pdf", null, "203.0.113.21"));
        byte[] big = java.util.Arrays.copyOf(pdf(), 10485761);
        failsWith(B2bError.B2B_UPLOAD_TOO_LARGE, () -> attachments.upload("a.pdf", big, "203.0.113.21"));
        assertThat(storage.objects).hasSize(before);
        String ip = "198.51.100.77";
        for (int i = 0; i < AttachmentService.MAX_UNBOUND_PER_IP; i++) {
            attachments.upload("a.pdf", pdf(), ip);
        }
        failsWith(CommonError.COMMON_RATE_LIMITED, () -> attachments.upload("a.pdf", pdf(), ip));
    }

    @Test
    void unusedUploadsAreRemovedAfterADayAndCannotBeUsedAnymore() {
        UploadReceipt old = attachments.upload("old.pdf", pdf(), "203.0.113.30");
        Map<String, Object> a = row("SELECT * FROM b2b_attachment ORDER BY id DESC LIMIT 1");
        UploadReceipt fresh = attachments.upload("fresh.pdf", pdf(), "203.0.113.30");
        String key = String.valueOf(a.get("object_key"));
        jdbc.sql("UPDATE b2b_attachment SET created_at = created_at - INTERVAL 25 HOUR WHERE id = ?")
                .param(a.get("id"))
                .update();
        // 删对象失败：行留着，但已不能再引用；下一轮成功
        storage.deleteFails = true;
        attachmentService.purge();
        assertThat(storage.objects).containsKey(key);
        jdbc.sql("UPDATE b2b_attachment SET created_at = UTC_TIMESTAMP(3) WHERE id = ?")
                .param(a.get("id"))
                .update();
        String email = email("acme-" + uid() + ".com");
        failsWith(
                B2bError.B2B_UPLOAD_INVALID,
                () -> inquiries.submit(form(email, b -> b.uploads = List.of(old.uploadToken()))));
        storage.deleteFails = false;
        jdbc.sql("UPDATE b2b_attachment SET created_at = created_at - INTERVAL 25 HOUR WHERE id = ?")
                .param(a.get("id"))
                .update();
        // 失败的退避：马上再跑一轮不动它，过了退避时间才再删
        attachmentService.purge();
        assertThat(storage.objects).containsKey(key);
        jdbc.sql("UPDATE b2b_attachment SET purge_at = purge_at - INTERVAL 61 MINUTE WHERE id = ?")
                .param(a.get("id"))
                .update();
        attachmentService.purge();
        assertThat(storage.objects).doesNotContainKey(key);
        assertThat(jdbcCount("b2b_attachment", "id = " + a.get("id"))).isZero();
        // 没到 24 小时的还能用
        assertThat(inquiries.submit(form(email, b -> b.uploads = List.of(fresh.uploadToken()))))
                .isNotNull();
    }

    // ---------------------------------------------------------------- 采购商看自己的

    @Test
    void buyersSeeOnlyTheirOwnInquiriesAndQuotes() throws Exception {
        String e1 = email("acme-" + uid() + ".com");
        long me = verified(e1);
        long other = verified(email("acme-" + uid() + ".com"));
        long chat = System.nanoTime();
        InquiryReceipt mine = inquiries.submit(chat(e1, chat));
        failsWith(B2bError.B2B_NOT_FOUND, () -> inquiries.myInquiry(other, mine.inquiryNo()));
        failsWith(B2bError.B2B_NOT_FOUND, () -> inquiries.myInquiry(me, "IQNOSUCH"));
        failsWith(B2bError.B2B_NOT_FOUND, () -> inquiries.myInquiry(me, null));
        assertThat(inquiries.myInquiry(me, mine.inquiryNo()).status()).isEqualTo(BuyerStatus.RECEIVED);
        assertThat(inquiries.myInquiry(me, mine.inquiryNo()).chatSessionId()).isEqualTo(chat);

        // 同一会话、另一个邮箱的询盘并入同一商机：商机的报价只有收件的联系人看得到
        String e2 = email("acme-" + uid() + ".com");
        long second = verified(e2);
        InquiryReceipt theirs = inquiries.submit(form(e2, b -> b.chatSessionId = chat));
        assertThat(theirs.opportunityNo()).isEqualTo(mine.opportunityNo());
        long opportunityId = ((Number) opportunity(mine.opportunityNo()).get("id")).longValue();
        quote(opportunityId, me, 1, "SENT", "1234.50");
        quote(opportunityId, me, 2, "SENT", "1200.00");
        quote(opportunityId, me, 3, "DRAFT", "1.00");
        MyInquiry v = inquiries.myInquiry(me, mine.inquiryNo());
        assertThat(v.status()).isEqualTo(BuyerStatus.QUOTED);
        assertThat(v.quotes()).extracting(InquiryApi.MyQuote::version).containsExactly(2, 1);
        assertThat(v.quotes().getFirst().total().toPlainString()).isEqualTo("1200.00");
        assertThat(inquiries.myInquiry(second, theirs.inquiryNo()).quotes()).isEmpty();
        assertThat(inquiries.myInquiry(second, theirs.inquiryNo()).status()).isEqualTo(BuyerStatus.RECEIVED);

        var page = inquiries.myInquiries(me, new PageQuery(1, 20));
        assertThat(page.items()).extracting(InquiryApi.MyInquiryRow::inquiryNo).contains(mine.inquiryNo());
        assertThat(page.items().getFirst().hasQuote()).isTrue();
        assertThat(page.total()).isEqualTo(countInquiries(me));
        assertThat(inquiries.myInquiries(me, new PageQuery(9, 20)).items()).isEmpty();
    }

    @Test
    void replyToComesFromConfig() {
        assertThat(config.getString("b2b.reply-to", "")).isEqualTo("partners@voyageseekllc.com");
    }

    // ---------------------------------------------------------------- 辅助

    /** 可改的表单。 */
    static final class Draft {
        String requestId = UUID.randomUUID().toString();
        InquirySource source = InquirySource.FORM;
        InquiryType type = InquiryType.WHOLESALE;
        String company = "Acme Gifts";
        String name = "Jane Buyer";
        String email;
        String phone;
        String market = "United States";
        String quantity = "SECRET-QTY";
        String message = "SECRET-MESSAGE";
        String productNote;
        List<String> slugs = List.of();
        List<String> uploads = List.of();
        String language = "en";
        String sourcePage;
        Map<String, String> utm = Map.of();
        String consent = "2026-11";
        Long contactId;
        Long chatSessionId;

        Draft(String email) {
            this.email = email;
        }

        Draft with(java.util.function.Consumer<Draft> change) {
            change.accept(this);
            return this;
        }

        SubmitInquiryCommand command() {
            return new SubmitInquiryCommand(
                    requestId,
                    source,
                    type,
                    company,
                    name,
                    email,
                    phone,
                    market,
                    quantity,
                    message,
                    productNote,
                    slugs,
                    uploads,
                    language,
                    sourcePage,
                    utm,
                    consent,
                    contactId,
                    chatSessionId,
                    "203.0.113.1");
        }
    }

    static SubmitInquiryCommand form(String email, java.util.function.Consumer<Draft> change) {
        return new Draft(email).with(change).command();
    }

    static SubmitInquiryCommand chat(String email, long chatSessionId) {
        return new Draft(email)
                .with(d -> {
                    d.source = InquirySource.CHAT;
                    d.message = null;
                    d.chatSessionId = chatSessionId;
                })
                .command();
    }

    record Staff(long id, String email) {}

    Staff staff(Long... roles) {
        String email = "b2b." + uid() + "@staff.example.test";
        long id = accounts.createAccount(new CreateAccountCommand(email, "B2B Staff", Set.of(roles), 1L))
                .accountId();
        return new Staff(id, email);
    }

    void rule(long category, long staffId) {
        jdbc.sql("REPLACE INTO b2b_assign_rule (category_id, staff_id, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(category, staffId)
                .update();
    }

    Object ownerOfNew(String slug) {
        InquiryReceipt r = inquiries.submit(
                form(email("acme-" + uid() + ".com"), b -> b.slugs = slug == null ? List.of() : List.of(slug)));
        return opportunity(r.opportunityNo()).get("owner_id");
    }

    /** 走完确认信的联系人。 */
    long verified(String email) throws Exception {
        InquiryReceipt r = inquiries.submit(form(email, b -> {}));
        return auth.consume(token(mailTo(email, r.inquiryNo()).get("Text").asString(), ""))
                .contactId();
    }

    static long category() {
        return System.nanoTime();
    }

    String listing(long category, String status, String en, String zh) {
        String slug = "p-" + uid();
        jdbc.sql("INSERT INTO b2b_listing (id, family_id, ref_no, slug, category_id, sort, content, status, version,"
                        + " created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, 1, ?, ?, ?, 0, ?, ?, 0, 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(
                        System.nanoTime(),
                        "VS-" + uid(),
                        slug,
                        category,
                        "{\"title\":{\"en\":\"" + en + "\",\"zh\":\"" + zh + "\"}}",
                        status)
                .update();
        return slug;
    }

    void quote(long opportunityId, long contactId, int version, String status, String total) {
        jdbc.sql(
                        "INSERT INTO b2b_quote (id, quote_no, opportunity_id, contact_id, version_no, status, currency, total,"
                                + " language, sent_at, created_at, updated_at)"
                                + " VALUES (?, ?, ?, ?, ?, ?, 'USD', ?, 'en', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(System.nanoTime(), "QT" + uid(), opportunityId, contactId, version, status, total)
                .update();
    }

    String ref(String slug) {
        return String.valueOf(
                row("SELECT ref_no FROM b2b_listing WHERE slug = ?", slug).get("ref_no"));
    }

    Map<String, Object> opportunity(String no) {
        return row("SELECT * FROM b2b_opportunity WHERE opportunity_no = ?", no);
    }

    List<String> events(String opportunityNo) {
        return jdbc.sql("SELECT e.type FROM b2b_opportunity_event e JOIN b2b_opportunity o ON o.id = e.opportunity_id"
                        + " WHERE o.opportunity_no = ? ORDER BY e.id")
                .param(opportunityNo)
                .query(String.class)
                .list();
    }

    String inquiryMeta(String opportunityNo) {
        return jdbc.sql("SELECT CAST(e.meta AS CHAR) FROM b2b_opportunity_event e JOIN b2b_opportunity o"
                        + " ON o.id = e.opportunity_id WHERE o.opportunity_no = ? AND e.type = 'INQUIRY'")
                .param(opportunityNo)
                .query(String.class)
                .single();
    }

    long contactIdOf(String inquiryNo) {
        return ((Number) row("SELECT contact_id FROM b2b_inquiry WHERE inquiry_no = ?", inquiryNo)
                        .get("contact_id"))
                .longValue();
    }

    Object companyOf(InquiryReceipt r) {
        return row("SELECT company_id FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo())
                .get("company_id");
    }

    long countInquiries(long contactId) {
        return jdbcCount("b2b_inquiry", "contact_id = " + contactId);
    }

    long jdbcCount(String table, String where) {
        return count("SELECT COUNT(*) FROM " + table + " WHERE " + where);
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    Map<String, Object> row(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query().singleRow();
    }

    String plain(Object secret) {
        return new String(cipher.decrypt((byte[]) secret), StandardCharsets.UTF_8);
    }

    static byte[] pdf() {
        return "%PDF-1.7\nminimal test document".getBytes(StandardCharsets.US_ASCII);
    }

    static String uid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    static String email(String domain) {
        return "buyer." + uid() + "@" + domain;
    }

    static void failsWith(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    interface Task<T> {
        T run(int i) throws Exception;
    }

    static <T> List<T> concurrently(int n, Task<T> task) throws Exception {
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit((Callable<T>) () -> {
                    ready.countDown();
                    go.await();
                    return task.run(index);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                try {
                    out.add(f.get(60, TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    throw e.getCause() instanceof Exception ex ? ex : e;
                }
            }
            return out;
        }
    }

    static String token(String text, String prefix) {
        Matcher m = LINK.matcher(text);
        assertThat(m.find()).as(text).isTrue();
        assertThat(m.group(1) == null ? "" : m.group(1)).isEqualTo(prefix);
        return m.group(2);
    }

    /** 等到这个地址收到主题含 subject 的信，返回全文。 */
    JsonNode mailTo(String address, String subject) throws Exception {
        return await().atMost(WAIT)
                .pollInterval(Duration.ofMillis(200))
                .until(
                        () -> {
                            for (JsonNode m : mails(address)) {
                                if (m.get("Subject").asString().contains(subject)) {
                                    return get("/api/v1/message/" + m.get("ID").asString());
                                }
                            }
                            return null;
                        },
                        java.util.Objects::nonNull);
    }

    /** 只数这几条商机的内部信：收件人在发信时才取，前面用例积压的信也会发给新安排的主管。 */
    List<JsonNode> mailsAbout(String address, List<InquiryReceipt> receipts) throws Exception {
        return mails(address).stream()
                .filter(m -> receipts.stream()
                        .anyMatch(r -> m.get("Subject").asString().contains(r.opportunityNo())))
                .toList();
    }

    List<JsonNode> mails(String address) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        get("/api/v1/search?limit=200&query=" + URLEncoder.encode("to:\"" + address + "\"", StandardCharsets.UTF_8))
                .get("messages")
                .forEach(out::add);
        return out;
    }

    JsonNode get(String path) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        return json.readTree(http.send(
                        HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                .body());
    }
}
