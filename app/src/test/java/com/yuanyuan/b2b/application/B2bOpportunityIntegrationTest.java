package com.yuanyuan.b2b.application;

import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.concurrently;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.failsWith;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.form;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.pdf;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.uid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.AssignRuleApi;
import com.yuanyuan.b2b.api.AttachmentApi;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.BuyerQuoteApi;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityAdminApi.ExportRow;
import com.yuanyuan.b2b.api.OpportunityAdminApi.ManualInquiryCommand;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityDetail;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityQuery;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityRow;
import com.yuanyuan.b2b.api.OpportunityAdminApi.TimelineItem;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.OpportunityStatus.BuyerStatus;
import com.yuanyuan.b2b.api.QuoteAdminApi;
import com.yuanyuan.b2b.api.QuoteAdminApi.CreateQuoteCommand;
import com.yuanyuan.b2b.api.QuoteAdminApi.QuoteContent;
import com.yuanyuan.b2b.api.QuoteAdminApi.QuoteLineInput;
import com.yuanyuan.b2b.api.QuoteAdminApi.QuoteView;
import com.yuanyuan.b2b.api.QuoteAdminApi.UpdateQuoteCommand;
import com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.MemoryStorage;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.events.b2b.ContactAnonymized;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.CreateAccountCommand;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 2 T7：商机动作与可见范围、报价、合并、提醒、匿名化、导出。真实 MySQL 与 SMTP（Mailpit）。 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.site-url=https://site.example.test/",
            "shop.admin.base-url=https://admin.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bOpportunityIntegrationTest {

    static final Duration WAIT = Duration.ofSeconds(30);
    static final long SALES_ROLE = 32L;
    static final long LEAD_ROLE = 33L;
    static final long CS_ROLE = 4L;
    static final LocalDate VALID =
            LocalDate.now(ZoneId.of("America/Los_Angeles")).plusDays(30);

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
        AnonymizedEvents anonymizedEvents() {
            return new AnonymizedEvents();
        }

        @Bean
        @Primary
        MemoryStorage memoryStorage() {
            return new MemoryStorage();
        }
    }

    /** ContactAnonymized 在步 3 才有订阅方：提交后收到的。 */
    static class AnonymizedEvents {
        final List<Long> ids = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        public void on(ContactAnonymized e) {
            ids.add(e.contactId());
        }

        /** bean 会被代理，字段只能经方法读。 */
        public List<Long> received() {
            return ids;
        }
    }

    @Autowired
    AnonymizedEvents anonymized;

    @Autowired
    InquiryApi inquiries;

    @Autowired
    OpportunityAdminApi opportunities;

    @Autowired
    QuoteAdminApi quotes;

    @Autowired
    BuyerQuoteApi buyerQuotes;

    @Autowired
    AssignRuleApi rules;

    @Autowired
    ContactPrivacyApi privacy;

    @Autowired
    ContactAnonymizer anonymizer;

    @Autowired
    FollowReminder reminder;

    @Autowired
    OpportunityAdminRepository adminRepository;

    @Autowired
    ContactApi contacts;

    @Autowired
    AttachmentApi attachments;

    @Autowired
    B2bTodoCounts todos;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    MemoryStorage storage;

    @Autowired
    SecretCipher cipher;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager txManager;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    record Staff(long id, String email) {}

    Staff sales;
    Staff other;
    Staff boss;
    B2bViewer me;
    B2bViewer colleague;
    B2bViewer lead;

    /** 每个用例一名业务员（sales，新商机都派给他）、另一名业务员（先停用，分派完再启用）、一名主管。 */
    @BeforeEach
    void staffing() {
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE login_email LIKE 'b2b.%@staff.example.test'")
                .update();
        jdbc.sql("DELETE FROM b2b_assign_rule").update();
        storage.deleteFails = false;
        sales = staff(SALES_ROLE);
        boss = staff(LEAD_ROLE);
        other = null;
        me = new B2bViewer(sales.id(), false);
        lead = new B2bViewer(boss.id(), true);
        colleague = new B2bViewer(-1L, false);
    }

    void withColleague() {
        other = staff(SALES_ROLE);
        colleague = new B2bViewer(other.id(), false);
    }

    // ---------------------------------------------------------------- 可见范围与越权

    @Test
    void salesmenSeeTheirOwnAndUnassignedOnlyAndEverythingElseIsNotFound() {
        Case c = inquiry();
        withColleague();
        String no = c.no();
        assertThat(opportunities.get(no, me).opportunityNo()).isEqualTo(no);
        assertThat(opportunities.get(no, lead).opportunityNo()).isEqualTo(no);
        assertThat(found(colleague, no)).isFalse();
        assertThat(found(me, no)).isTrue();
        assertThat(found(lead, no)).isTrue();

        String quoteNo = quote(no, me);
        long attachment = attach(c);
        List<Runnable> forbidden = List.of(
                () -> opportunities.get(no, colleague),
                () -> tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.FOLLOWING, null, colleague)),
                () -> tx(() -> opportunities.claim(no, v(no), colleague)),
                () -> tx(() -> opportunities.transfer(no, v(no), other.id(), null, colleague)),
                () -> tx(() -> opportunities.addNote(no, "hi", colleague)),
                () -> tx(() ->
                        opportunities.scheduleFollowUp(no, v(no), Instant.now().plusSeconds(600), colleague)),
                () -> opportunities.reveal(no, null, colleague),
                () -> opportunities.requireAttachment(no, attachment, colleague),
                () -> quotes.list(no, colleague),
                () -> quotes.get(no, quoteNo, colleague),
                () -> quotes.pdf(no, quoteNo, colleague),
                () -> tx(() -> {
                    quotes.create(new CreateQuoteCommand(no, null, content()), colleague);
                }),
                () -> tx(() -> quotes.update(new UpdateQuoteCommand(no, quoteNo, 0, null, content()), colleague)),
                () -> tx(() -> quotes.send(no, quoteNo, 0, colleague)),
                () -> opportunities.get("OPNOSUCH", lead));
        for (Runnable r : forbidden) {
            failsWith(B2bError.B2B_NOT_FOUND, r::run);
        }
        // 没落下任何东西
        assertThat(opportunities.get(no, me).status()).isEqualTo(OpportunityStatus.NEW);

        // 未分派的都看得到；业务员只能领取
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = NULL WHERE opportunity_no = ?")
                .param(no)
                .update();
        OpportunityDetail d = opportunities.get(no, colleague);
        assertThat(d.actions()).containsExactly(OpportunityAction.CLAIM);
        assertThat(d.targets()).isEmpty();
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> opportunities.addNote(no, "before claiming", colleague)));
        tx(() -> opportunities.claim(no, v(no), colleague));
        assertThat(opportunities.get(no, colleague).owner().staffId()).isEqualTo(other.id());
        failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.get(no, me));
        // 已有负责人的不能再领取
        failsWith(B2bError.B2B_ACTION_NOT_ALLOWED, () -> tx(() -> opportunities.claim(no, v(no), lead)));
    }

    @Test
    void twoSalesmenClaimingTheSameOpportunityOnlyOneGetsIt() throws Exception {
        Case c = inquiry();
        withColleague();
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = NULL WHERE opportunity_no = ?")
                .param(c.no())
                .update();
        int version = v(c.no());
        List<Boolean> won = concurrently(2, i -> {
            try {
                tx(() -> opportunities.claim(c.no(), version, i == 0 ? me : colleague));
                return true;
            } catch (BizException e) {
                return false;
            }
        });
        assertThat(won).containsExactlyInAnyOrder(true, false);
    }

    @Test
    void attachmentsBelongToTheOpportunityInThePath() {
        Case a = inquiry();
        Case b = inquiry();
        long file = attach(a);
        opportunities.requireAttachment(a.no(), file, me);
        failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.requireAttachment(b.no(), file, lead));
        failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.requireAttachment(a.no(), 1L, lead));
    }

    @Test
    void contactsAreMaskedUntilRevealedAndOnlyTheOpportunitysOwnContacts() {
        Case a = inquiry();
        Case b = inquiry();
        OpportunityDetail d = opportunities.get(a.no(), me);
        assertThat(d.contacts()).hasSize(1);
        assertThat(d.contacts().getFirst().name()).isEqualTo("J*** B***");
        assertThat(d.contacts().getFirst().email()).startsWith("b***@").isNotEqualTo(a.email());
        assertThat(d.contacts().getFirst().verified()).isFalse();
        assertThat(d.inquiries().getFirst().message()).isEqualTo("SECRET-MESSAGE");
        OpportunityAdminApi.ContactReveal r = opportunities.reveal(a.no(), null, me);
        assertThat(r.email()).isEqualTo(a.email());
        assertThat(r.name()).isEqualTo("Jane Buyer");
        failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.reveal(a.no(), b.contactId(), lead));
        // 表单与资料不同的值只在 reveal 里
        inquiries.submit(form(a.email(), x -> {
            x.name = "Mallory Other";
            x.chatSessionId = null;
        }));
        String second = lastOpportunity(a.contactId());
        OpportunityDetail d2 = opportunities.get(second, lead);
        assertThat(d2.inquiries().getFirst().diffFields()).containsExactly("contactName");
        assertThat(json.writeValueAsString(d2)).doesNotContain("Mallory").doesNotContain(a.email());
        assertThat(opportunities.reveal(second, null, lead).diffs().values())
                .containsExactly(Map.of("contactName", "Mallory Other"));
    }

    // ---------------------------------------------------------------- 状态

    @Test
    void statusMovesFollowThePolicyAndNeedReasonsAndVersions() {
        Case c = inquiry();
        String no = c.no();
        int version = v(no);
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> opportunities.changeStatus(no, version, OpportunityStatus.LOST, " ", me)));
        tx(() -> opportunities.scheduleFollowUp(no, version, Instant.now().plusSeconds(3600), me));
        failsWith(
                B2bError.B2B_CONFLICT,
                () -> tx(() -> opportunities.changeStatus(no, version, OpportunityStatus.SAMPLING, null, me)));
        tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.SAMPLING, null, me));
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.FOLLOWING, null, me)));
        tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.LOST, "价格谈不拢", me));
        OpportunityDetail lost = opportunities.get(no, me);
        assertThat(lost.closeReason()).isEqualTo("价格谈不拢");
        assertThat(lost.closedAt()).isNotNull();
        assertThat(lost.nextFollowAt()).isNull();
        assertThat(lost.actions()).containsExactly(OpportunityAction.NOTE);
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.FOLLOWING, null, me)));
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.WON, null, lead)));
        tx(() -> opportunities.reopen(no, v(no), "客户又来了", lead));
        OpportunityDetail reopened = opportunities.get(no, me);
        assertThat(reopened.status()).isEqualTo(OpportunityStatus.FOLLOWING);
        assertThat(reopened.closeReason()).isNull();
        assertThat(reopened.closedAt()).isNull();
        List<TimelineItem> moves = reopened.timeline().stream()
                .filter(t -> t.type().equals("STATUS"))
                .toList();
        assertThat(moves.stream().map(TimelineItem::toStatus))
                .containsExactly(OpportunityStatus.FOLLOWING, OpportunityStatus.LOST, OpportunityStatus.SAMPLING);
        assertThat(moves.get(1).note()).isEqualTo("价格谈不拢");
        assertThat(moves.get(1).actor().staffId()).isEqualTo(sales.id());
        // 没关闭的不能“重开”
        failsWith(B2bError.B2B_ACTION_NOT_ALLOWED, () -> tx(() -> opportunities.reopen(no, v(no), null, lead)));
        assertThat(opportunities.get(no, lead).status()).isEqualTo(OpportunityStatus.FOLLOWING);
        // 事件不带原因
        assertThat(publications(no)).isNotEmpty().allSatisfy(e -> assertThat(e).doesNotContain("谈不拢"));
    }

    @Test
    void writesMustRunInTheCallersTransaction() {
        Case c = inquiry();
        assertThatThrownBy(() -> opportunities.addNote(c.no(), "x", me))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void notesAreEncryptedAndCountAsTheFirstFollowUp() {
        Case c = inquiry();
        assertThat(opportunities.get(c.no(), me).firstFollowedAt()).isNull();
        tx(() -> opportunities.addNote(c.no(), "打过电话 +1 415 555 0100", me));
        OpportunityDetail d = opportunities.get(c.no(), me);
        assertThat(d.firstFollowedAt()).isNotNull();
        assertThat(d.timeline().getFirst().note()).contains("打过电话");
        byte[] raw = (byte[])
                row("SELECT note_cipher FROM b2b_opportunity_event WHERE opportunity_id = ? AND type = 'NOTE'", c.id())
                        .get("note_cipher");
        assertThat(new String(raw, StandardCharsets.ISO_8859_1)).doesNotContain("415 555");
    }

    @Test
    void transferGoesOnlyToActiveStaffWithAccessAndMailsTheNewOwner() throws Exception {
        Case c = inquiry();
        withColleague();
        Staff cs = staff(CS_ROLE);
        String no = c.no();
        failsWith(
                B2bError.B2B_STAFF_NOT_ASSIGNABLE,
                () -> tx(() -> opportunities.transfer(no, v(no), cs.id(), null, me)));
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> opportunities.transfer(no, v(no), sales.id(), null, me)));
        tx(() -> opportunities.transfer(no, v(no), other.id(), "客户在东部", me));
        failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.get(no, me));
        OpportunityDetail d = opportunities.get(no, colleague);
        TimelineItem t = d.timeline().getFirst();
        assertThat(t.type()).isEqualTo("ASSIGNED");
        assertThat(t.target().staffId()).isEqualTo(other.id());
        assertThat(t.actor().staffId()).isEqualTo(sales.id());
        assertThat(t.note()).isEqualTo("客户在东部");
        JsonNode mail = mailTo(other.email(), "已转交给你");
        assertThat(mail.get("Text").asString())
                .contains(no)
                .contains("https://admin.example.test/b2b/opportunities/" + no)
                .doesNotContain("东部")
                .doesNotContain(c.email());
        // 停用的不能转
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE id = ?")
                .param(sales.id())
                .update();
        failsWith(
                B2bError.B2B_STAFF_NOT_ASSIGNABLE,
                () -> tx(() -> opportunities.transfer(no, v(no), sales.id(), null, colleague)));
    }

    // ---------------------------------------------------------------- 手工建

    @Test
    void manualOpportunitiesBelongToTheirCreatorAndSendNoConfirmation() throws Exception {
        withColleague();
        String email = "buyer." + uid() + "@acme-" + uid() + ".com";
        ManualInquiryCommand cmd = manual(email, null);
        InquiryReceipt r = opportunities.createManual(cmd, colleague);
        assertThat(opportunities.createManual(cmd, colleague)).isEqualTo(r);
        OpportunityDetail d = opportunities.get(r.opportunityNo(), colleague);
        assertThat(d.owner().staffId()).isEqualTo(other.id());
        assertThat(d.source()).isEqualTo(InquirySource.MANUAL);
        TimelineItem first = d.timeline().stream()
                .filter(t -> t.type().equals("INQUIRY"))
                .findFirst()
                .orElseThrow();
        assertThat(first.actorType()).isEqualTo("STAFF");
        assertThat(first.actor().staffId()).isEqualTo(other.id());
        // 主管可指定；业务员指定别人无效，归自己
        assertThat(opportunities
                        .get(
                                opportunities
                                        .createManual(manual(null, sales.id()), lead)
                                        .opportunityNo(),
                                lead)
                        .owner()
                        .staffId())
                .isEqualTo(sales.id());
        assertThat(opportunities
                        .get(
                                opportunities
                                        .createManual(manual(null, sales.id()), colleague)
                                        .opportunityNo(),
                                colleague)
                        .owner()
                        .staffId())
                .isEqualTo(other.id());
        failsWith(
                B2bError.B2B_STAFF_NOT_ASSIGNABLE,
                () -> opportunities.createManual(manual(null, staff(CS_ROLE).id()), lead));
        mailTo(other.email(), r.opportunityNo());
        assertThat(mails(email)).isEmpty();
    }

    // ---------------------------------------------------------------- 报价

    @Test
    void quoteAmountsAreComputedByTheServerAndSentQuotesAreLocked() throws Exception {
        Case c = inquiry();
        String no = c.no();
        String quoteNo = quote(no, me);
        QuoteView q = quotes.get(no, quoteNo, me);
        assertThat(q.versionNo()).isEqualTo(1);
        assertThat(q.editable()).isTrue();
        assertThat(q.lines().get(0).unitPrice()).isEqualByComparingTo("0.085");
        assertThat(q.lines().get(0).lineTotal()).isEqualTo(Money.usd("425.00"));
        assertThat(q.lines().get(1).lineTotal()).isEqualTo(Money.usd("3.70"));
        assertThat(q.total()).isEqualTo(Money.usd("428.70"));
        assertThat(opportunities.get(no, me).status()).isEqualTo(OpportunityStatus.NEW);
        assertThat(buyerQuotes.listForInquiry(c.contactId(), c.inquiryNo())).isEmpty();
        assertThat(buyerQuotes.pdf(c.contactId(), quoteNo)).isEmpty();
        // 最多一份草稿
        failsWith(
                B2bError.B2B_QUOTE_DRAFT_EXISTS,
                () -> tx(() -> {
                    quotes.create(new CreateQuoteCommand(no, null, content()), me);
                }));

        tx(() -> quotes.send(no, quoteNo, 0, me));
        QuoteView sent = quotes.get(no, quoteNo, me);
        assertThat(sent.sent()).isTrue();
        assertThat(sent.editable()).isFalse();
        assertThat(opportunities.get(no, me).status()).isEqualTo(OpportunityStatus.QUOTED);
        failsWith(
                B2bError.B2B_QUOTE_LOCKED,
                () -> tx(
                        () -> quotes.update(new UpdateQuoteCommand(no, quoteNo, sent.version(), null, content()), me)));
        failsWith(B2bError.B2B_QUOTE_LOCKED, () -> tx(() -> quotes.send(no, quoteNo, sent.version(), me)));

        // 新改动出新版本；买家看到全部已发送的，新的在前
        String second = quote(no, me);
        assertThat(quotes.get(no, second, me).versionNo()).isEqualTo(2);
        assertThat(buyerQuotes.listForInquiry(c.contactId(), c.inquiryNo())).hasSize(1);
        tx(() -> quotes.send(no, second, 0, me));
        assertThat(buyerQuotes.listForInquiry(c.contactId(), c.inquiryNo()).stream()
                        .map(BuyerQuoteApi.BuyerQuote::quoteNo))
                .containsExactly(second, quoteNo);
        assertThat(inquiries.myInquiry(c.contactId(), c.inquiryNo()).status()).isEqualTo(BuyerStatus.QUOTED);

        // 邮件只有报价号与账户链接
        JsonNode mail = mailTo(c.email(), quoteNo);
        assertThat(mail.get("Text").asString())
                .contains("https://site.example.test/account")
                .doesNotContain("428.70");
        assertThat(mail.get("ReplyTo").get(0).get("Address").asString()).isEqualTo("partners@voyageseekllc.com");

        // 别人拿不到
        Case stranger = inquiry();
        assertThat(buyerQuotes.pdf(stranger.contactId(), quoteNo)).isEmpty();
        assertThat(buyerQuotes.listForInquiry(stranger.contactId(), c.inquiryNo()))
                .isEmpty();
        assertThat(publications(quoteNo))
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e).doesNotContain("428.70"));
    }

    @Test
    void invalidQuotesAreRejected() {
        Case c = inquiry();
        String no = c.no();
        for (QuoteContent bad : List.of(
                content("EUR", line("A", 1, "1.00")),
                content("USD", line("A", 0, "1.00")),
                content("USD", line("A", -5, "1.00")),
                content("USD", line("A", 1, "0.00001")),
                content("USD", line("A", 1, "-1")),
                content("USD", line(" ", 1, "1.00")),
                content("USD", new QuoteLineInput(1L, null, "A", 1, null, new BigDecimal("1"))))) {
            failsWith(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    () -> tx(() -> {
                        quotes.create(new CreateQuoteCommand(no, null, bad), me);
                    }));
        }
        Case other = inquiry();
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> {
                    quotes.create(new CreateQuoteCommand(no, other.contactId(), content()), me);
                }));
        // 发送前缺内容
        String quoteNo = tx(() -> quotes.create(
                new CreateQuoteCommand(
                        no,
                        null,
                        new QuoteContent("USD", null, LocalDate.now().minusDays(3), null, null, null, List.of())),
                me));
        assertThatThrownBy(() -> tx(() -> quotes.send(no, quoteNo, 0, me)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("B2B_QUOTE_INCOMPLETE");
                    assertThat(e.details()).containsEntry("fields", List.of("lines", "tradeTerms", "validUntil"));
                });
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> quotes.update(
                        new UpdateQuoteCommand(
                                no,
                                quoteNo,
                                0,
                                null,
                                new QuoteContent("USD", "FOB", VALID.plusYears(2), null, null, null, List.of())),
                        me)));
        // 关闭的商机不能再报价
        tx(() -> opportunities.changeStatus(no, v(no), OpportunityStatus.LOST, "x", me));
        failsWith(B2bError.B2B_ACTION_NOT_ALLOWED, () -> tx(() -> quotes.send(no, quoteNo, 0, me)));
    }

    @Test
    void concurrentSendsAndEditsLeaveOneSentQuoteWithTheContentThatWasSent() throws Exception {
        Case c = inquiry();
        String no = c.no();
        String quoteNo = quote(no, me);
        List<String> results = concurrently(6, i -> {
            try {
                if (i % 2 == 0) {
                    tx(() -> quotes.send(no, quoteNo, 0, me));
                    return "sent";
                }
                tx(() -> quotes.update(
                        new UpdateQuoteCommand(no, quoteNo, 0, null, content("USD", line("Edited " + i, 1, "9.99"))),
                        me));
                return "edited";
            } catch (BizException e) {
                return e.code();
            }
        });
        // 恰好一个成功：先发的锁住，先改的让发送版本不符
        assertThat(results.stream().filter(r -> r.equals("sent") || r.equals("edited")))
                .hasSize(1);
        QuoteView q = quotes.get(no, quoteNo, me);
        if (results.contains("sent")) {
            assertThat(q.sent()).isTrue();
            assertThat(q.total()).isEqualTo(Money.usd("428.70"));
        } else {
            assertThat(q.sent()).isFalse();
            assertThat(q.total()).isEqualTo(Money.usd("9.99"));
        }
        assertThat(countSent(quoteNo)).isEqualTo(q.sent() ? 1 : 0);
    }

    @Test
    void concurrentDraftsOnlyOneIsCreated() throws Exception {
        Case c = inquiry();
        List<Boolean> ok = concurrently(4, i -> {
            try {
                quote(c.no(), me);
                return true;
            } catch (BizException e) {
                return false;
            }
        });
        assertThat(ok.stream().filter(x -> x)).hasSize(1);
    }

    @Test
    void quotePdfsUseTheContactsLanguageAndStayTheSameAfterSending() throws Exception {
        Case c = inquiry("zh");
        String no = c.no();
        String quoteNo = tx(() ->
                quotes.create(new CreateQuoteCommand(no, null, content("USD", line("珐琅徽章 😀", 5000, "0.085"))), me));
        String draft = text(quotes.pdf(no, quoteNo, me).bytes());
        assertThat(draft)
                .contains("报价单")
                .contains("草稿")
                .contains("珐琅徽章")
                .contains("□")
                .contains("0.085");
        tx(() -> quotes.send(no, quoteNo, 0, me));
        BuyerQuoteApi.QuotePdf pdf = buyerQuotes.pdf(c.contactId(), quoteNo).orElseThrow();
        assertThat(pdf.fileName()).isEqualTo(quoteNo + ".pdf");
        String sent = text(pdf.bytes());
        assertThat(sent)
                .contains("报价单")
                .contains("Acme Gifts")
                .contains("425.00")
                .contains("FOB Ningbo")
                .doesNotContain("草稿")
                .doesNotContain(c.email())
                .doesNotContain("Jane");
        // 公司后来改名，发出去的不变
        jdbc.sql(
                        "UPDATE b2b_company SET name = 'Renamed Inc' WHERE id = (SELECT company_id FROM b2b_contact WHERE id = ?)")
                .param(c.contactId())
                .update();
        assertThat(text(buyerQuotes.pdf(c.contactId(), quoteNo).orElseThrow().bytes()))
                .isEqualTo(sent);
        assertThat(text(quotes.pdf(no, quoteNo, me).bytes())).isEqualTo(sent);

        Case en = inquiry();
        String q2 = quote(en.no(), me);
        assertThat(text(quotes.pdf(en.no(), q2, me).bytes()))
                .contains("Quotation")
                .contains("DRAFT")
                .contains("Unit price (USD)");
    }

    // ---------------------------------------------------------------- 合并

    @Test
    void mergingMovesEverythingAndStaysTraceable() {
        Case a = inquiry();
        Case b = inquiry();
        Case z = inquiry();
        tx(() -> opportunities.addNote(a.no(), "A 的备注", me));
        String quoteA = quote(a.no(), me);
        tx(() -> quotes.send(a.no(), quoteA, 0, me));
        String quoteB = quote(b.no(), me);
        tx(() -> quotes.send(b.no(), quoteB, 0, me));
        String draftA = quote(a.no(), me);
        assertThat(quotes.get(a.no(), draftA, me).versionNo()).isEqualTo(2);
        Instant follow = Instant.now().plusSeconds(7200);
        tx(() -> opportunities.scheduleFollowUp(a.no(), v(a.no()), follow, me));

        // 业务员不能合并；自己并自己不行；版本不符不行
        failsWith(B2bError.B2B_ACTION_NOT_ALLOWED, () -> tx(() -> opportunities.merge(b.no(), v(b.no()), a.no(), me)));
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> opportunities.merge(b.no(), v(b.no()), b.no(), lead)));
        failsWith(B2bError.B2B_CONFLICT, () -> tx(() -> opportunities.merge(b.no(), 99, a.no(), lead)));
        assertThat(opportunities.get(b.no(), lead).duplicates()).isNotNull();

        tx(() -> opportunities.merge(b.no(), v(b.no()), a.no(), lead));
        OpportunityDetail keep = opportunities.get(b.no(), me);
        assertThat(keep.mergedFrom()).containsExactly(a.no());
        assertThat(keep.inquiries().stream().map(OpportunityAdminApi.InquiryCard::inquiryNo))
                .containsExactlyInAnyOrder(a.inquiryNo(), b.inquiryNo());
        assertThat(keep.contacts()).hasSize(2);
        assertThat(keep.nextFollowAt()).isNotNull();
        TimelineItem note = keep.timeline().stream()
                .filter(t -> t.type().equals("NOTE"))
                .findFirst()
                .orElseThrow();
        assertThat(note.note()).isEqualTo("A 的备注");
        assertThat(note.originOpportunityNo()).isEqualTo(a.no());
        assertThat(keep.timeline().getFirst().meta()).containsEntry("from", a.no());
        OpportunityDetail gone = opportunities.get(a.no(), me);
        assertThat(gone.status()).isEqualTo(OpportunityStatus.INVALID);
        assertThat(gone.mergedInto()).isEqualTo(b.no());
        assertThat(gone.actions()).isEmpty();
        assertThat(gone.timeline()).hasSize(1);
        assertThat(gone.timeline().getFirst().meta()).containsEntry("into", b.no());
        // 被并的没有任何动作，也不能再并；列表默认不含
        failsWith(B2bError.B2B_ACTION_NOT_ALLOWED, () -> tx(() -> opportunities.addNote(a.no(), "x", me)));
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED, () -> tx(() -> opportunities.merge(z.no(), v(z.no()), a.no(), lead)));
        assertThat(found(me, a.no())).isFalse();

        // 报价：买家按询盘照样看到发给自己的，PDF 能下；后台在保留的一条看到整组；草稿改到保留的一条并重排版本
        assertThat(buyerQuotes.listForInquiry(a.contactId(), a.inquiryNo()).stream()
                        .map(BuyerQuoteApi.BuyerQuote::quoteNo))
                .containsExactly(quoteA);
        assertThat(buyerQuotes.listForInquiry(b.contactId(), b.inquiryNo()).stream()
                        .map(BuyerQuoteApi.BuyerQuote::quoteNo))
                .containsExactly(quoteB);
        assertThat(buyerQuotes.pdf(a.contactId(), quoteA)).isPresent();
        assertThat(inquiries.myInquiry(a.contactId(), a.inquiryNo()).quotes()).hasSize(1);
        assertThat(inquiries.myInquiry(a.contactId(), a.inquiryNo()).status()).isEqualTo(BuyerStatus.QUOTED);
        assertThat(inquiries.myInquiry(b.contactId(), b.inquiryNo()).quotes()).hasSize(1);
        assertThat(keep.quotes().stream().map(QuoteView::quoteNo)).containsExactlyInAnyOrder(quoteA, quoteB, draftA);
        QuoteView draft = quotes.get(b.no(), draftA, me);
        assertThat(draft.versionNo()).isEqualTo(3);
        assertThat(draft.opportunityNo()).isEqualTo(b.no());
        assertThat(draft.contactId()).isEqualTo(a.contactId());
        tx(() -> quotes.send(b.no(), draftA, draft.version(), me));
        assertThat(buyerQuotes.listForInquiry(a.contactId(), a.inquiryNo())).hasSize(2);

        // 再并一次：之前并进来的也直接指到最后保留的一条，报价仍看得到
        tx(() -> opportunities.merge(z.no(), v(z.no()), b.no(), lead));
        assertThat(opportunities.get(a.no(), lead).mergedInto()).isEqualTo(z.no());
        assertThat(opportunities.get(z.no(), lead).mergedFrom()).containsExactlyInAnyOrder(a.no(), b.no());
        assertThat(buyerQuotes.listForInquiry(a.contactId(), a.inquiryNo())).hasSize(2);
        TimelineItem note2 = opportunities.get(z.no(), lead).timeline().stream()
                .filter(t -> t.type().equals("NOTE"))
                .findFirst()
                .orElseThrow();
        assertThat(note2.originOpportunityNo()).isEqualTo(a.no());
    }

    @Test
    void draftsOnBothSidesBlockTheMergeAndWonOnesCannotBeMergedAway() {
        Case a = inquiry();
        Case b = inquiry();
        quote(a.no(), me);
        quote(b.no(), me);
        failsWith(
                B2bError.B2B_QUOTE_DRAFT_EXISTS, () -> tx(() -> opportunities.merge(b.no(), v(b.no()), a.no(), lead)));
        assertThat(opportunities.get(a.no(), me).mergedInto()).isNull();
        Case won = inquiry();
        tx(() -> opportunities.changeStatus(won.no(), v(won.no()), OpportunityStatus.WON, null, me));
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> opportunities.merge(b.no(), v(b.no()), won.no(), lead)));
        // 保留的一条须未关闭
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> opportunities.merge(won.no(), v(won.no()), b.no(), lead)));
    }

    @Test
    void mergedOpportunitiesAreVisibleOnlyThroughTheOwnerOfTheKeptOne() {
        // 未分派的并入同事的；自己的并入同事的；保留单转交给同事
        withColleague();
        Case unassigned = inquiry();
        Case mine = inquiry();
        Case keep = inquiry();
        Case moved = inquiry();
        Case keep2 = inquiry();
        own(unassigned, null);
        own(mine, sales.id());
        own(keep, other.id());
        own(moved, sales.id());
        own(keep2, sales.id());
        Map<Case, String> quoteOf = new java.util.LinkedHashMap<>();
        for (Case c : List.of(unassigned, mine, moved)) {
            String q = quote(c.no(), lead);
            tx(() -> quotes.send(c.no(), q, 0, lead));
            quoteOf.put(c, q);
        }
        tx(() -> opportunities.merge(keep.no(), v(keep.no()), unassigned.no(), lead));
        tx(() -> opportunities.merge(keep.no(), v(keep.no()), mine.no(), lead));
        tx(() -> opportunities.merge(keep2.no(), v(keep2.no()), moved.no(), lead));
        // 转交前自己还看得到
        assertThat(opportunities.get(moved.no(), me).mergedInto()).isEqualTo(keep2.no());
        assertThat(quotes.get(moved.no(), quoteOf.get(moved), me).sent()).isTrue();
        tx(() -> opportunities.transfer(keep2.no(), v(keep2.no()), other.id(), null, lead));

        quoteOf.forEach((c, q) -> {
            for (Runnable x : List.<Runnable>of(
                    () -> opportunities.get(c.no(), me),
                    () -> opportunities.reveal(c.no(), null, me),
                    () -> quotes.list(c.no(), me),
                    () -> quotes.get(c.no(), q, me),
                    () -> quotes.pdf(c.no(), q, me),
                    () -> tx(() -> opportunities.addNote(c.no(), "x", me)))) {
                failsWith(B2bError.B2B_NOT_FOUND, x::run);
            }
            OpportunityQuery all =
                    new OpportunityQuery(Set.of(), null, null, false, null, null, null, null, false, c.no(), true);
            assertThat(nos(me, all)).isEmpty();
            assertThat(opportunities.export(all, me, 10, false)).isEmpty();
            // 保留单的负责人看得到被并的，能下 PDF；列表与导出一致
            assertThat(opportunities.get(c.no(), colleague).actions()).isEmpty();
            assertThat(quotes.pdf(c.no(), q, colleague).bytes()).isNotEmpty();
            assertThat(nos(colleague, all)).containsExactly(c.no());
            assertThat(opportunities.export(all, colleague, 10, false)).hasSize(1);
            // 被合并的不给看联系方式，去保留的一条看
            failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.reveal(c.no(), null, colleague));
            failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.reveal(c.no(), null, lead));
        });
        assertThat(opportunities.reveal(keep.no(), mine.contactId(), colleague).email())
                .isEqualTo(mine.email());
    }

    @Test
    void theKeptOneInheritsOwnerQueueAndQuotedStatus() {
        Case source = inquiry();
        String q = quote(source.no(), me);
        tx(() -> quotes.send(source.no(), q, 0, me));
        Case keep = inquiry("en", b -> b.type = InquiryType.OTHER);
        assertThat(opportunities.get(keep.no(), lead).queue()).isEqualTo(OpportunityQueue.OTHER);
        assertThat(opportunities.get(keep.no(), lead).owner()).isNull();
        tx(() -> opportunities.merge(keep.no(), v(keep.no()), source.no(), lead));
        OpportunityDetail d = opportunities.get(keep.no(), me);
        assertThat(d.queue()).isEqualTo(OpportunityQueue.SALES);
        assertThat(d.type()).isEqualTo(InquiryType.WHOLESALE);
        assertThat(d.owner().staffId()).isEqualTo(sales.id());
        assertThat(d.status()).isEqualTo(OpportunityStatus.QUOTED);
        assertThat(d.timeline().stream()
                        .filter(t -> "MERGE".equals(t.meta().get("by")))
                        .map(TimelineItem::type))
                .containsExactlyInAnyOrder("QUEUE", "ASSIGNED");
        assertThat(d.timeline().stream()
                        .filter(t -> t.type().equals("STATUS") && t.originOpportunityNo() == null)
                        .map(TimelineItem::toStatus))
                .containsExactly(OpportunityStatus.QUOTED);
        // 状态在 QUOTED 之后的不动，队列不降
        Case other2 = inquiry("en", b -> b.type = InquiryType.OTHER);
        tx(() -> opportunities.changeStatus(keep.no(), v(keep.no()), OpportunityStatus.NEGOTIATING, null, me));
        tx(() -> opportunities.merge(keep.no(), v(keep.no()), other2.no(), lead));
        assertThat(opportunities.get(keep.no(), me).status()).isEqualTo(OpportunityStatus.NEGOTIATING);
        assertThat(opportunities.get(keep.no(), me).queue()).isEqualTo(OpportunityQueue.SALES);
    }

    @Test
    void draftsCanBeDeletedAndReaddressed() {
        Case a = inquiry();
        Case b = inquiry();
        tx(() -> opportunities.merge(a.no(), v(a.no()), b.no(), lead));
        String no = a.no();
        String quoteNo = quote(no, me);
        // 换收件人：同一商机的另一个联系人可以，别人的不行
        Case stranger = inquiry();
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() ->
                        quotes.update(new UpdateQuoteCommand(no, quoteNo, 0, stranger.contactId(), content()), me)));
        // 不存在的、别的商机上已匿名化的，返回一样
        tx(() -> privacy.anonymize(stranger.contactId()));
        Case fresh = inquiry();
        for (long foreign : new long[] {1L, stranger.contactId()}) {
            failsWith(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    () -> tx(() -> quotes.update(new UpdateQuoteCommand(no, quoteNo, 0, foreign, content()), me)));
            failsWith(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    () -> tx(() -> {
                        quotes.create(new CreateQuoteCommand(fresh.no(), foreign, content()), me);
                    }));
        }
        tx(() -> quotes.update(new UpdateQuoteCommand(no, quoteNo, 0, b.contactId(), content()), me));
        assertThat(quotes.get(no, quoteNo, me).contactId()).isEqualTo(b.contactId());
        tx(() -> quotes.update(new UpdateQuoteCommand(no, quoteNo, 1, null, content()), me));
        assertThat(quotes.get(no, quoteNo, me).contactId()).isEqualTo(b.contactId());
        // 删草稿
        withColleague();
        failsWith(B2bError.B2B_NOT_FOUND, () -> tx(() -> quotes.deleteDraft(no, quoteNo, 2, colleague)));
        failsWith(B2bError.B2B_CONFLICT, () -> tx(() -> quotes.deleteDraft(no, quoteNo, 0, me)));
        tx(() -> quotes.deleteDraft(no, quoteNo, 2, me));
        failsWith(B2bError.B2B_NOT_FOUND, () -> quotes.get(no, quoteNo, me));
        assertThat(opportunities.get(no, me).timeline().getFirst().meta()).containsEntry("action", "DELETED");
        String next = quote(no, me);
        assertThat(quotes.get(no, next, me).versionNo()).isEqualTo(1);
        tx(() -> quotes.send(no, next, 0, me));
        failsWith(B2bError.B2B_QUOTE_LOCKED, () -> tx(() -> quotes.deleteDraft(no, next, 1, me)));
    }

    // ---------------------------------------------------------------- 列表、待办、导出

    @Test
    void listFiltersAndTodoCountsFollowTheVisibleScope() {
        String market = "Market-" + uid();
        Case a = inquiry("en", b -> b.market = market);
        Case b = inquiry("en", x -> x.market = market);
        Case o = inquiry("en", x -> {
            x.market = market;
            x.type = InquiryType.SUPPLIER_BRAND;
        });
        withColleague();
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = ? WHERE opportunity_no = ?")
                .params(other.id(), b.no())
                .update();
        assertThat(nos(me, q(market))).containsExactlyInAnyOrder(a.no(), o.no());
        assertThat(nos(colleague, q(market))).containsExactlyInAnyOrder(b.no(), o.no());
        assertThat(nos(lead, q(market))).hasSize(3);
        assertThat(nos(
                        lead,
                        new OpportunityQuery(
                                Set.of(),
                                OpportunityQueue.OTHER,
                                null,
                                false,
                                null,
                                market,
                                null,
                                null,
                                false,
                                null,
                                false)))
                .containsExactly(o.no());
        assertThat(nos(
                        lead,
                        new OpportunityQuery(
                                Set.of(), null, other.id(), false, null, market, null, null, false, null, false)))
                .containsExactly(b.no());
        assertThat(nos(
                        lead,
                        new OpportunityQuery(Set.of(), null, null, true, null, market, null, null, false, null, false)))
                .containsExactly(o.no());
        assertThat(nos(
                        lead,
                        new OpportunityQuery(
                                Set.of(OpportunityStatus.WON),
                                null,
                                null,
                                false,
                                null,
                                market,
                                null,
                                null,
                                false,
                                null,
                                false)))
                .isEmpty();
        assertThat(nos(
                        lead,
                        new OpportunityQuery(
                                Set.of(), null, null, false, null, null, null, null, false, a.inquiryNo(), false)))
                .containsExactly(a.no());
        assertThat(nos(
                        me,
                        new OpportunityQuery(
                                Set.of(), null, null, false, null, null, null, null, false, b.no(), false)))
                .isEmpty();
        // 通配符按字面
        assertThat(nos(lead, q("%"))).isEmpty();

        Map<String, Long> mine = opportunities.todoCounts(me);
        Map<String, Long> theirs = opportunities.todoCounts(colleague);
        assertThat(mine.get("B2B_OPPORTUNITY_NEW")).isEqualTo(1 + unassignedNew());
        assertThat(theirs.get("B2B_OPPORTUNITY_NEW")).isEqualTo(1 + unassignedNew());
        Map<String, Long> all = todos.countTodo(TodoScope.OPS, 1L, List.of());
        assertThat(all)
                .containsKeys(
                        "B2B_OPPORTUNITY_NEW", "B2B_FOLLOW_DUE", "B2B_OTHER_INQUIRY", "B2B_LISTING_PRODUCT_RETIRED");
        assertThat(all).containsAllEntriesOf(opportunities.todoCounts(lead));
        assertThat(all.get("B2B_OPPORTUNITY_NEW")).isGreaterThanOrEqualTo(2);
        long due = mine.get("B2B_FOLLOW_DUE");
        jdbc.sql(
                        "UPDATE b2b_opportunity SET next_follow_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE opportunity_no = ?")
                .param(a.no())
                .update();
        assertThat(opportunities.todoCounts(me).get("B2B_FOLLOW_DUE")).isEqualTo(due + 1);
        assertThat(nos(
                        me,
                        new OpportunityQuery(Set.of(), null, null, false, null, market, null, null, true, null, false)))
                .containsExactly(a.no());
        assertThat(opportunities.search(q(market), me, new PageQuery(1, 20)).items().stream()
                        .filter(OpportunityRow::followDue))
                .hasSize(1);
    }

    @Test
    void exportsMaskContactsUnlessAskedAndFollowTheVisibleScope() {
        String market = "Export-" + uid();
        Case a = inquiry("en", b -> {
            b.market = market;
            b.company = "=cmd|' /C calc'!A0";
            b.phone = "+1 415 555 0177";
        });
        List<ExportRow> masked = opportunities.export(q(market), me, 100, false);
        assertThat(masked).hasSize(1);
        assertThat(masked.getFirst().email()).startsWith("b***@").isNotEqualTo(a.email());
        assertThat(masked.getFirst().phone()).isEqualTo("***77");
        assertThat(masked.getFirst().contactName()).isEqualTo("J*** B***");
        assertThat(masked.getFirst().inquiryCount()).isEqualTo(1);
        ExportRow plain = opportunities.export(q(market), lead, 100, true).getFirst();
        assertThat(plain.email()).isEqualTo(a.email());
        assertThat(plain.phone()).isEqualTo("+1 415 555 0177");
        assertThat(opportunities.export(q(market), colleague, 100, true)).isEmpty();
    }

    // ---------------------------------------------------------------- 分派规则

    @Test
    void assignRulesDecideTheOwnerAndOnlyAcceptStaffWithAccess() {
        long category = category();
        withColleague();
        failsWith(B2bError.B2B_NOT_FOUND, () -> rules.save(1L, other.id(), boss.id()));
        failsWith(
                B2bError.B2B_STAFF_NOT_ASSIGNABLE,
                () -> rules.save(category, staff(CS_ROLE).id(), boss.id()));
        rules.save(category, other.id(), boss.id());
        assertThat(rule(category).staff().staffId()).isEqualTo(other.id());
        assertThat(rule(category).staffActive()).isTrue();
        String slug = listing(category);
        Case c = inquiry("en", b -> b.slugs = List.of(slug));
        assertThat(opportunities.get(c.no(), lead).owner().staffId()).isEqualTo(other.id());
        assertThat(nos(
                        lead,
                        new OpportunityQuery(
                                Set.of(), null, null, false, category, null, null, null, false, null, false)))
                .containsExactly(c.no());
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE id = ?")
                .param(other.id())
                .update();
        assertThat(rule(category).staffActive()).isFalse();
        rules.remove(category);
        assertThat(rule(category).staff()).isNull();
        assertThat(rules.assignableStaff().stream().map(AssignRuleApi.AssignableStaff::staffId))
                .contains(sales.id(), boss.id())
                .doesNotContain(other.id());
    }

    // ---------------------------------------------------------------- 提醒

    @Test
    void followUpsAreRemindedOncePerDueTimeAndNewOnesToTheLead() throws Exception {
        Case c = inquiry();
        Case closed = inquiry();
        tx(() -> opportunities.addNote(c.no(), "followed", me));
        for (Case x : List.of(c, closed)) {
            jdbc.sql("UPDATE b2b_opportunity SET next_follow_at = UTC_TIMESTAMP(3) - INTERVAL 5 MINUTE WHERE id = ?")
                    .param(x.id())
                    .update();
        }
        tx(() -> opportunities.changeStatus(closed.no(), v(closed.no()), OpportunityStatus.LOST, "x", me));
        reminder.remind();
        reminder.remind();
        JsonNode due = mailTo(sales.email(), "待跟进");
        assertThat(mails(sales.email(), "待跟进")).hasSize(1);
        assertThat(due.get("Text").asString())
                .contains("下次跟进到期")
                .contains("https://admin.example.test/b2b/opportunities/" + c.no())
                .doesNotContain(c.email());
        // 改了时间再到期，再提醒一次
        jdbc.sql("UPDATE b2b_opportunity SET next_follow_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE id = ?")
                .param(c.id())
                .update();
        reminder.remind();
        reminder.remind();
        await().atMost(WAIT).until(() -> mails(sales.email(), "待跟进").size() == 2);

        // 新商机 4 小时没首次跟进 → 主管，一次；已跟进的不算
        Case late = inquiry();
        jdbc.sql("UPDATE b2b_opportunity SET created_at = UTC_TIMESTAMP(3) - INTERVAL 239 MINUTE WHERE id = ?")
                .param(late.id())
                .update();
        reminder.remind();
        assertThat(firstReminded(late)).isFalse();
        jdbc.sql("UPDATE b2b_opportunity SET created_at = UTC_TIMESTAMP(3) - INTERVAL 5 HOUR WHERE id = ?")
                .param(late.id())
                .update();
        reminder.remind();
        reminder.remind();
        assertThat(firstReminded(late)).isTrue();
        assertThat(firstReminded(c)).isFalse();
        await().atMost(WAIT).until(() -> mails(boss.email(), late.no()).size() == 1);
        assertThat(mails(sales.email(), late.no()).stream()
                        .filter(m -> m.get("Subject").asString().contains("待跟进")))
                .isEmpty();
    }

    // ---------------------------------------------------------------- 匿名化

    @Test
    void anonymizingLeavesNoPersonalDataAnywhere() throws Exception {
        String marker = "Zq" + uid();
        String domain = "acme-" + uid() + ".com";
        String email = "anon." + uid() + "@" + domain;
        String upload =
                attachments.upload(marker + "-logo.pdf", pdf(), "203.0.113.9").uploadToken();
        InquiryReceipt r = inquiries.submit(form(email, b -> {
            b.company = marker + " Company";
            b.name = marker + " Name";
            b.phone = "+1 415 555 0188";
            b.market = "USA call +1 415 555 0188";
            b.message = marker + " message";
            b.quantity = marker + " qty";
            b.productNote = marker + " product";
            b.uploads = List.of(upload);
            b.sourcePage = "/" + marker;
            b.utm = Map.of("campaign", marker);
        }));
        inquiries.submit(form(email, b -> b.name = marker + " Diff"));
        Case c = of(r, email);
        tx(() -> opportunities.addNote(c.no(), marker + " note", me));
        String quoteNo = tx(() -> quotes.create(
                new CreateQuoteCommand(
                        c.no(),
                        null,
                        new QuoteContent(
                                "USD",
                                marker + " terms",
                                VALID,
                                marker + " lead",
                                marker + " pay",
                                marker + " remark",
                                List.of(line(marker + " pin", 1, "1.00")))),
                me));
        tx(() -> quotes.send(c.no(), quoteNo, 0, me));
        String draft = quote(c.no(), me);
        tx(() -> opportunities.changeStatus(c.no(), v(c.no()), OpportunityStatus.LOST, marker + " reason", me));
        long file = opportunities
                .get(c.no(), me)
                .inquiries()
                .getFirst()
                .attachments()
                .getFirst()
                .attachmentId();
        String key = String.valueOf(
                row("SELECT object_key FROM b2b_attachment WHERE id = ?", file).get("object_key"));
        mailTo(email, "Your quotation");
        assertThat(storage.objects).containsKey(key);

        // 对象存储出错：库里照样清干净，附件立即读不到，留给任务重试
        storage.deleteFails = true;
        ContactPrivacyApi.AnonymizeResult first = tx(() -> privacy.anonymize(c.contactId()));
        assertThat(first.alreadyAnonymized()).isFalse();
        assertThat(first.inquiries()).isEqualTo(2);
        assertThat(first.attachments()).isEqualTo(1);
        assertThat(privacy.purgeFiles(c.contactId())).isEqualTo(1);
        assertThat(storage.objects).containsKey(key);
        failsWith(B2bError.B2B_NOT_FOUND, () -> attachments.read(file, 1L));
        failsWith(B2bError.B2B_NOT_FOUND, () -> opportunities.requireAttachment(c.no(), file, lead));
        assertThat(row("SELECT deleted_at FROM b2b_attachment WHERE id = ?", file)
                        .get("deleted_at"))
                .isNull();
        storage.deleteFails = false;
        anonymizer.purgePending();
        assertThat(storage.objects).doesNotContainKey(key);
        assertThat(row("SELECT deleted_at FROM b2b_attachment WHERE id = ?", file)
                        .get("deleted_at"))
                .isNotNull();

        // 全库 b2b 表：没有明文，密文列都空了
        assertThat(everywhere(marker.toLowerCase(java.util.Locale.ROOT))).isEmpty();
        assertThat(everywhere(email)).isEmpty();
        assertThat(everywhere("555 0188")).isEmpty();
        Map<String, Object> contact = row("SELECT * FROM b2b_contact WHERE id = ?", c.contactId());
        assertThat(contact.get("status")).isEqualTo("ANONYMIZED");
        for (String col : List.of("email_hash", "email_cipher", "name_cipher", "phone_cipher", "market")) {
            assertThat(contact.get(col)).as(col).isNull();
        }
        assertThat(row("SELECT name, dedup_key FROM b2b_company WHERE id = ?", contact.get("company_id")))
                .containsEntry("name", "")
                .containsEntry("dedup_key", null);
        for (Map<String, Object> q : jdbc.sql("SELECT * FROM b2b_inquiry WHERE contact_id = ?")
                .param(c.contactId())
                .query()
                .listOfRows()) {
            for (String col : List.of(
                    "message_cipher",
                    "quantity_note_cipher",
                    "product_note_cipher",
                    "contact_diff_cipher",
                    "request_fingerprint",
                    "source_page",
                    "utm")) {
                assertThat(q.get(col)).as(col).isNull();
            }
            assertThat(q.get("anonymized_at")).isNotNull();
        }
        assertThat(count("SELECT COUNT(*) FROM b2b_contact_token WHERE contact_id = " + c.contactId()))
                .isZero();
        // 统计还在
        assertThat(opportunities.get(c.no(), lead).status()).isEqualTo(OpportunityStatus.LOST);
        assertThat(quotes.get(c.no(), quoteNo, lead).total()).isEqualTo(Money.usd("1.00"));
        OpportunityDetail d = opportunities.get(c.no(), lead);
        assertThat(d.contacts().getFirst().anonymized()).isTrue();
        assertThat(d.contacts().getFirst().email()).isNull();

        // 会话失效、报价看不到、联系方式看不到、草稿发不出去
        assertThat(contacts.isActive(c.contactId())).isFalse();
        failsWith(B2bError.B2B_NOT_FOUND, () -> contacts.profile(c.contactId()));
        assertThat(buyerQuotes.pdf(c.contactId(), quoteNo)).isEmpty();
        assertThat(buyerQuotes.listForInquiry(c.contactId(), c.inquiryNo())).isEmpty();
        failsWith(B2bError.B2B_CONTACT_ANONYMIZED, () -> opportunities.reveal(c.no(), null, lead));
        // 草稿一并删了；还要给他建报价不行
        tx(() -> opportunities.reopen(c.no(), v(c.no()), null, lead));
        failsWith(B2bError.B2B_NOT_FOUND, () -> quotes.get(c.no(), draft, lead));
        failsWith(
                B2bError.B2B_CONTACT_ANONYMIZED,
                () -> tx(() -> {
                    quotes.create(new CreateQuoteCommand(c.no(), null, content()), lead);
                }));
        QuoteView kept = quotes.get(c.no(), quoteNo, lead);
        assertThat(kept.tradeTerms()).isNull();
        assertThat(kept.leadTime()).isNull();
        assertThat(kept.paymentTerms()).isNull();
        assertThat(kept.remark()).isNull();
        assertThat(kept.lines().getFirst().title()).isEmpty();
        assertThat(kept.lines().getFirst().quantity()).isEqualTo(1);

        // 可重跑；事件发布过
        assertThat(tx(() -> privacy.anonymize(c.contactId())).alreadyAnonymized())
                .isTrue();
        assertThat(privacy.purgeFiles(c.contactId())).isZero();
        assertThat(anonymized.received()).filteredOn(id -> id == c.contactId()).hasSize(2);
        // 同一邮箱再来是新联系人
        assertThat(of(inquiries.submit(form(email, b -> {})), email).contactId())
                .isNotEqualTo(c.contactId());
    }

    @Test
    void theCompanyNameStaysWhileAnotherContactUsesIt() {
        String domain = "shared-" + uid() + ".com";
        Case a = inquiryOf("a." + uid() + "@" + domain);
        Case b = inquiryOf("b." + uid() + "@" + domain);
        Object company = row("SELECT company_id FROM b2b_contact WHERE id = ?", a.contactId())
                .get("company_id");
        assertThat(row("SELECT company_id FROM b2b_contact WHERE id = ?", b.contactId())
                        .get("company_id"))
                .isEqualTo(company);
        tx(() -> privacy.anonymize(a.contactId()));
        assertThat(row("SELECT name FROM b2b_company WHERE id = ?", company).get("name"))
                .isEqualTo("Acme Gifts");
        assertThat(opportunities.reveal(b.no(), null, lead).email()).isEqualTo(b.email());
        tx(() -> privacy.anonymize(b.contactId()));
        assertThat(row("SELECT name FROM b2b_company WHERE id = ?", company).get("name"))
                .isEqualTo("");
        failsWith(B2bError.B2B_NOT_FOUND, () -> tx(() -> privacy.anonymize(1L)));
    }

    @Test
    void anonymizingWhileTheBuyerSubmitsNeverLeavesAnInquiryUnderTheAnonymizedContact() throws Exception {
        Case c = inquiry();
        concurrently(4, i -> {
            if (i == 0) {
                for (int n = 0; n < 5; n++) {
                    try {
                        tx(() -> privacy.anonymize(c.contactId()));
                        break;
                    } catch (BizException e) {
                        // 与提交撞上：重来
                    }
                }
            } else {
                inquiries.submit(form(c.email(), b -> {}));
            }
            return null;
        });
        assertThat(contacts.isActive(c.contactId())).isFalse();
        assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE contact_id = " + c.contactId()
                        + " AND message_cipher IS NOT NULL"))
                .isZero();
    }

    @Test
    void anonymizingWhileMergingClearsTheNotesOfBothSides() throws Exception {
        for (int round = 0; round < 5; round++) {
            Case a = inquiry();
            Case b = inquiry();
            tx(() -> opportunities.addNote(a.no(), "note of A", me));
            tx(() -> opportunities.addNote(b.no(), "note of B", me));
            concurrently(2, i -> {
                for (int n = 0; n < 10; n++) {
                    try {
                        if (i == 0) {
                            tx(() -> privacy.anonymize(a.contactId()));
                        } else {
                            tx(() -> opportunities.merge(b.no(), v(b.no()), a.no(), lead));
                        }
                        return null;
                    } catch (BizException e) {
                        assertThat(e.code()).isEqualTo("B2B_CONFLICT");
                    }
                }
                throw new AssertionError("did not settle: " + i);
            });
            assertThat(opportunities.get(a.no(), lead).mergedInto()).isEqualTo(b.no());
            assertThat(status(a)).isEqualTo("ANONYMIZED");
            // A 的备注无论挂在哪一条上都没了；先合并后匿名化的，B 的也一并清（分不清写的是谁）
            assertThat(count("SELECT COUNT(*) FROM b2b_opportunity_event WHERE note_cipher IS NOT NULL AND"
                            + " (opportunity_id = " + a.id() + " OR origin_opportunity_id = " + a.id() + ")"))
                    .isZero();
            assertThat(count("SELECT COUNT(*) FROM b2b_inquiry WHERE contact_id = " + a.contactId()
                            + " AND message_cipher IS NOT NULL"))
                    .isZero();
        }
    }

    @Test
    void exportsPageByCursorWithoutGapsOrDuplicates() {
        String market = "Scan-" + uid();
        Set<String> expected = new java.util.HashSet<>();
        for (int i = 0; i < 7; i++) {
            expected.add(inquiry("en", b -> b.market = market).no());
        }
        // 同一毫秒建的也不漏
        jdbc.sql("UPDATE b2b_opportunity SET created_at = '2026-11-01 00:00:00.000' WHERE market = ?")
                .param(market)
                .update();
        List<String> seen = new ArrayList<>();
        OpportunityAdminRepository.Filter f = new OpportunityAdminRepository.Filter(
                List.of(),
                null,
                null,
                false,
                null,
                market,
                null,
                null,
                false,
                null,
                false,
                true,
                0L,
                java.time.LocalDateTime.now());
        OpportunityAdminRepository.ViewRow last = null;
        while (true) {
            List<OpportunityAdminRepository.ViewRow> page =
                    adminRepository.scan(f, last == null ? null : last.createdAt(), last == null ? 0 : last.id(), 2);
            page.forEach(x -> seen.add(x.opportunityNo()));
            if (page.size() < 2) {
                break;
            }
            last = page.getLast();
        }
        assertThat(seen).hasSize(7).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(opportunities.export(q(market), lead, 3, false)).hasSize(3);
    }

    @Test
    void retentionAnonymizesOnlyContactsWithoutActivityForTheWholePeriod() {
        Case old = inquiry();
        Case oldButWorkedOn = inquiry();
        Case recent = inquiry();
        for (Case c : List.of(old, oldButWorkedOn)) {
            jdbc.sql("UPDATE b2b_contact SET last_activity_at = UTC_TIMESTAMP(3) - INTERVAL 25 MONTH WHERE id = ?")
                    .param(c.contactId())
                    .update();
        }
        jdbc.sql("UPDATE b2b_opportunity SET last_activity_at = UTC_TIMESTAMP(3) - INTERVAL 25 MONTH WHERE id = ?")
                .param(old.id())
                .update();
        anonymizer.retain();
        assertThat(status(old)).isEqualTo("ANONYMIZED");
        assertThat(status(oldButWorkedOn)).isEqualTo("UNVERIFIED");
        assertThat(status(recent)).isEqualTo("UNVERIFIED");
    }

    // ---------------------------------------------------------------- 辅助

    /** @param id 商机 id */
    record Case(long id, String no, String inquiryNo, long contactId, String email) {}

    Case inquiry() {
        return inquiry("en");
    }

    Case inquiry(String language) {
        return inquiry(language, b -> {});
    }

    Case inquiry(String language, java.util.function.Consumer<B2bInquiryIntegrationTest.Draft> change) {
        String email = "buyer." + uid() + "@acme-" + uid() + ".com";
        return of(
                inquiries.submit(form(email, b -> {
                    b.language = language;
                    change.accept(b);
                })),
                email);
    }

    Case inquiryOf(String email) {
        return of(inquiries.submit(form(email, b -> {})), email);
    }

    Case of(InquiryReceipt r, String email) {
        Map<String, Object> q =
                row("SELECT contact_id, opportunity_id FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo());
        return new Case(
                ((Number) q.get("opportunity_id")).longValue(),
                r.opportunityNo(),
                r.inquiryNo(),
                ((Number) q.get("contact_id")).longValue(),
                email);
    }

    void own(Case c, Long ownerId) {
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = ? WHERE id = ?")
                .params(ownerId, c.id())
                .update();
    }

    long attach(Case c) {
        String token = attachments.upload("a.pdf", pdf(), "203.0.113.9").uploadToken();
        InquiryReceipt r = inquiries.submit(form(c.email(), b -> b.uploads = List.of(token)));
        long id = ((Number) row(
                                "SELECT a.id FROM b2b_attachment a JOIN b2b_inquiry i ON i.id = a.inquiry_id WHERE i.inquiry_no = ?",
                                r.inquiryNo())
                        .get("id"))
                .longValue();
        // 放到同一条商机
        jdbc.sql("UPDATE b2b_inquiry SET opportunity_id = ? WHERE inquiry_no = ?")
                .params(c.id(), r.inquiryNo())
                .update();
        return id;
    }

    Staff staff(Long role) {
        String email = "b2b." + uid() + "@staff.example.test";
        long id = accounts.createAccount(new CreateAccountCommand(email, "Staff " + uid(), Set.of(role), 1L))
                .accountId();
        return new Staff(id, email);
    }

    ManualInquiryCommand manual(String email, Long owner) {
        return new ManualInquiryCommand(
                UUID.randomUUID().toString(),
                InquiryType.WHOLESALE,
                "Manual Co",
                "Manual Buyer",
                email == null ? "buyer." + uid() + "@acme-" + uid() + ".com" : email,
                null,
                "Canada",
                null,
                "met at the fair",
                null,
                List.of(),
                "en",
                owner);
    }

    static QuoteLineInput line(String title, long quantity, String price) {
        return new QuoteLineInput(null, "VS-1", title, quantity, "pcs", new BigDecimal(price));
    }

    static QuoteContent content(String currency, QuoteLineInput... lines) {
        return new QuoteContent(currency, "FOB Ningbo", VALID, "30 days", "30% deposit", null, List.of(lines));
    }

    /** 425.00 + 3.70。 */
    static QuoteContent content() {
        return content("USD", line("Enamel pin", 5000, "0.085"), line("Gift box", 3, "1.2345"));
    }

    String quote(String no, B2bViewer viewer) {
        return tx(() -> quotes.create(new CreateQuoteCommand(no, null, content()), viewer));
    }

    static OpportunityQuery q(String market) {
        return new OpportunityQuery(Set.of(), null, null, false, null, market, null, null, false, null, false);
    }

    List<String> nos(B2bViewer viewer, OpportunityQuery query) {
        return opportunities.search(query, viewer, new PageQuery(1, 100)).items().stream()
                .map(OpportunityRow::opportunityNo)
                .toList();
    }

    boolean found(B2bViewer viewer, String no) {
        return !nos(viewer, new OpportunityQuery(Set.of(), null, null, false, null, null, null, null, false, no, false))
                .isEmpty();
    }

    long unassignedNew() {
        return count("SELECT COUNT(*) FROM b2b_opportunity WHERE owner_id IS NULL AND status = 'NEW'"
                + " AND queue = 'SALES' AND merged_into IS NULL");
    }

    AssignRuleApi.AssignRule rule(long category) {
        return rules.list().stream()
                .filter(r -> r.categoryId() == category)
                .findFirst()
                .orElseThrow();
    }

    long category() {
        long id = System.nanoTime();
        jdbc.sql(
                        "INSERT INTO b2b_category (id, slug, name, intro, sort, enabled, version, created_by, updated_by, created_at,"
                                + " updated_at) VALUES (?, ?, '{\"en\":\"Pins\",\"zh\":\"徽章\"}', '{\"en\":\"i\",\"zh\":\"i\"}', 0, 1, 0, 1, 1,"
                                + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(id, "c-" + uid())
                .update();
        return id;
    }

    String listing(long category) {
        String slug = "p-" + uid();
        jdbc.sql("INSERT INTO b2b_listing (id, family_id, ref_no, slug, category_id, sort, content, status, version,"
                        + " created_by, updated_by, created_at, updated_at)"
                        + " VALUES (?, 1, ?, ?, ?, 0, '{\"title\":{\"en\":\"Pin\",\"zh\":\"徽章\"}}', 'PUBLISHED', 0, 1, 1,"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(System.nanoTime(), "VS-" + uid(), slug, category)
                .update();
        return slug;
    }

    String lastOpportunity(long contactId) {
        return jdbc.sql("SELECT opportunity_no FROM b2b_opportunity WHERE contact_id = ? ORDER BY id DESC LIMIT 1")
                .param(contactId)
                .query(String.class)
                .single();
    }

    int v(String no) {
        return jdbc.sql("SELECT version FROM b2b_opportunity WHERE opportunity_no = ?")
                .param(no)
                .query(Integer.class)
                .single();
    }

    String status(Case c) {
        return String.valueOf(row("SELECT status FROM b2b_contact WHERE id = ?", c.contactId())
                .get("status"));
    }

    boolean firstReminded(Case c) {
        return row("SELECT first_follow_reminded_at FROM b2b_opportunity WHERE id = ?", c.id())
                        .get("first_follow_reminded_at")
                != null;
    }

    long countSent(String quoteNo) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE EVENT_TYPE LIKE '%QuoteSent' AND SERIALIZED_EVENT LIKE ?")
                .param("%" + quoteNo + "%")
                .query(Long.class)
                .single();
    }

    /** b2b_* 各表里（含解密后的密文列）出现这段文字的地方。 */
    List<String> everywhere(String needle) {
        List<String> hits = new ArrayList<>();
        List<String> tables = jdbc.sql(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()"
                                + " AND table_name IN ('b2b_company', 'b2b_contact', 'b2b_contact_token', 'b2b_inquiry', 'b2b_inquiry_item',"
                                + " 'b2b_attachment', 'b2b_opportunity', 'b2b_opportunity_event', 'b2b_quote', 'b2b_quote_line', 'operation_log',"
                                + " 'notification_retry_payload',"
                                + " 'event_publication', 'EVENT_PUBLICATION', 'notification_send_log')")
                .query(String.class)
                .list();
        assertThat(tables.size()).isGreaterThanOrEqualTo(13);
        for (String t : tables) {
            for (Map<String, Object> r : jdbc.sql("SELECT * FROM " + t).query().listOfRows()) {
                r.forEach((k, v) -> {
                    String s = v instanceof byte[] b ? plainOrRaw(b) : String.valueOf(v);
                    if (s.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                        hits.add(t + "." + k);
                    }
                });
            }
        }
        return hits;
    }

    String plainOrRaw(byte[] b) {
        try {
            return new String(cipher.decrypt(b), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return new String(b, StandardCharsets.ISO_8859_1);
        }
    }

    List<String> publications(String like) {
        return jdbc.sql("SELECT SERIALIZED_EVENT FROM EVENT_PUBLICATION WHERE SERIALIZED_EVENT LIKE ?")
                .param("%" + like + "%")
                .query(String.class)
                .list();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    Map<String, Object> row(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query().singleRow();
    }

    <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(txManager).execute(s -> work.get());
    }

    void tx(Runnable work) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> work.run());
    }

    static String text(byte[] pdf) throws Exception {
        try (PDDocument d = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(d);
        }
    }

    JsonNode mailTo(String address, String subject) throws Exception {
        return await().atMost(WAIT)
                .pollInterval(Duration.ofMillis(200))
                .until(
                        () -> {
                            List<JsonNode> m = mails(address, subject);
                            return m.isEmpty()
                                    ? null
                                    : get("/api/v1/message/"
                                            + m.getFirst().get("ID").asString());
                        },
                        java.util.Objects::nonNull);
    }

    List<JsonNode> mails(String address, String subject) throws Exception {
        return mails(address).stream()
                .filter(m -> m.get("Subject").asString().contains(subject))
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
