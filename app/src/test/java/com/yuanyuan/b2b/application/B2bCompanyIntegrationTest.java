package com.yuanyuan.b2b.application;

import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.concurrently;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.failsWith;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.form;
import static com.yuanyuan.b2b.application.B2bInquiryIntegrationTest.uid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.CompanyAdminApi;
import com.yuanyuan.b2b.api.CompanyAdminApi.CompanyDetail;
import com.yuanyuan.b2b.api.CompanyAdminApi.CompanyEdit;
import com.yuanyuan.b2b.api.CompanyAdminApi.CompanyQuery;
import com.yuanyuan.b2b.api.CompanyAdminApi.CompanyRow;
import com.yuanyuan.b2b.api.CompanyAdminApi.ContactEdit;
import com.yuanyuan.b2b.api.CompanyAdminApi.ContactItem;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.api.ContactAuthApi;
import com.yuanyuan.b2b.api.ContactAuthApi.ContactSession;
import com.yuanyuan.b2b.api.ContactDiffField;
import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityDetail;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.CreateAccountCommand;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 波 E：后台采购商（公司、联系人更正、邮箱更正、采纳差异）。真实 MySQL 与 SMTP（Mailpit）。 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.site-url=https://site.example.test/"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bCompanyIntegrationTest {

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
    }

    @Autowired
    CompanyAdminApi companies;

    @Autowired
    OpportunityAdminApi opportunities;

    @Autowired
    InquiryApi inquiries;

    @Autowired
    ContactApi contacts;

    @Autowired
    ContactAuthApi auth;

    @Autowired
    ContactPrivacyApi privacy;

    @Autowired
    ContactTokens tokens;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    SecretCipher cipher;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager txManager;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    B2bViewer me;
    B2bViewer colleague;
    B2bViewer lead;

    /** 每个用例一名业务员（新商机都派给他）与一名主管；同事不参与轮转，只作为别的查看人。 */
    @BeforeEach
    void staffing() {
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE login_email LIKE 'b2b.%@staff.example.test'")
                .update();
        jdbc.sql("DELETE FROM b2b_assign_rule").update();
        me = new B2bViewer(staff(32L), false);
        lead = new B2bViewer(staff(33L), true);
        colleague = new B2bViewer(-1L, false);
    }

    // ---------------------------------------------------------------- 可见范围

    @Test
    void salesmenSeeOnlyCompaniesOfTheOpportunitiesTheyCanSee() {
        Case c = inquiry();
        assertThat(companies.get(c.company(), me).editable()).isTrue();
        assertThat(companies.get(c.company(), lead).editable()).isTrue();
        assertThat(found(c, me)).isTrue();
        assertThat(found(c, lead)).isTrue();
        assertThat(found(c, colleague)).isFalse();
        int contactVersion = contactVersion(c);
        List<Runnable> forbidden = List.of(
                () -> companies.get(c.company(), colleague),
                () -> tx(() -> companies.updateCompany(c.company(), edit("Renamed"), colleague)),
                () -> tx(() -> companies.correctContact(
                        c.contact(), new ContactEdit(contactVersion, "X", null, null), colleague)),
                () -> tx(() -> companies.adoptDiff(
                        c.contact(),
                        contactVersion,
                        c.inquiryNo(),
                        EnumSet.of(ContactDiffField.CONTACT_NAME),
                        colleague)),
                () -> companies.get(1L, lead),
                () -> tx(() -> companies.updateCompany(1L, edit("X"), lead)),
                () -> tx(() -> companies.correctContact(1L, new ContactEdit(0, "X", null, null), lead)),
                () -> tx(() -> companies.correctEmail(1L, 0, "x@example.com", lead)));
        for (Runnable r : forbidden) {
            failsWith(B2bError.B2B_NOT_FOUND, r::run);
        }
        // 更正邮箱只给主管
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> companies.correctEmail(c.contact(), contactVersion, "x@example.com", me)));

        // 未分派的都看得到，但要先领取才能改
        own(c, null);
        CompanyDetail d = companies.get(c.company(), colleague);
        assertThat(d.editable()).isFalse();
        assertThat(d.contacts()).extracting(ContactItem::editable).containsExactly(false);
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> companies.updateCompany(c.company(), edit("Renamed"), colleague)));
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> companies.correctContact(
                        c.contact(), new ContactEdit(contactVersion, "X", null, null), colleague)));
        // 写方法须在调用方的事务里
        assertThatThrownBy(() -> companies.updateCompany(c.company(), edit("Renamed"), lead))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(companies.get(c.company(), lead).version()).isZero();
    }

    @Test
    void aSharedCompanyShowsEachSalesmanOnlyHisOwnPeople() {
        String domain = "shared-" + uid() + ".com";
        Case a = inquiry("a." + uid() + "@" + domain, b -> b.company = "Shared Co");
        Case b = inquiry("b." + uid() + "@" + domain, x -> x.company = "Shared Co., Ltd.");
        assertThat(b.company()).isEqualTo(a.company());
        own(b, -1L);
        CompanyDetail mine = companies.get(a.company(), me);
        assertThat(mine.contacts()).extracting(ContactItem::contactId).containsExactly(a.contact());
        assertThat(mine.opportunities())
                .extracting(CompanyAdminApi.OpportunityItem::opportunityNo)
                .containsExactly(a.no());
        assertThat(mine.inquiries())
                .extracting(CompanyAdminApi.InquiryItem::inquiryNo)
                .containsExactly(a.inquiryNo());
        CompanyRow row = row("Shared Co", me, a.company());
        assertThat(row.contactCount()).isEqualTo(1);
        assertThat(row.opportunityCount()).isEqualTo(1);
        CompanyRow all = row("Shared Co", lead, a.company());
        assertThat(all.contactCount()).isEqualTo(2);
        assertThat(all.opportunityCount()).isEqualTo(2);
        assertThat(all.lastActivityAt()).isNotNull();
        failsWith(
                B2bError.B2B_NOT_FOUND,
                () -> tx(() -> companies.correctContact(
                        b.contact(), new ContactEdit(contactVersion(b), "X", null, null), me)));

        // 被合并的按保留的一条算：合并到同事的一条之后我就看不到了
        tx(() -> opportunities.merge(b.no(), v(b.no()), a.no(), lead));
        failsWith(B2bError.B2B_NOT_FOUND, () -> companies.get(a.company(), me));
        assertThat(companies.get(a.company(), colleague).contacts()).hasSize(2);
        assertThat(row("Shared Co", colleague, a.company()).opportunityCount()).isEqualTo(1);
    }

    @Test
    void theListFiltersByNameMarketOpenAndMine() {
        String tag = uid();
        Case a = inquiry("a." + tag + "@aa-" + tag + ".com", b -> {
            b.company = "Alpha 100%_" + tag + " Gifts";
            b.market = "Germany";
        });
        Case b = inquiry("b." + tag + "@bb-" + tag + ".com", x -> {
            x.company = "Beta " + tag;
            x.market = "Canada";
        });
        own(b, null);
        tx(() -> opportunities.changeStatus(
                a.no(), v(a.no()), com.yuanyuan.b2b.api.OpportunityStatus.LOST, "no budget", me));
        assertThat(ids(new CompanyQuery(tag, null, false, false), me))
                .containsExactlyInAnyOrder(a.company(), b.company());
        // 通配符按原字符
        assertThat(ids(new CompanyQuery("0%_" + tag, null, false, false), me)).containsExactly(a.company());
        assertThat(ids(new CompanyQuery("%" + tag + "%x", null, false, false), me))
                .isEmpty();
        assertThat(ids(new CompanyQuery(tag, "Can", false, false), me)).containsExactly(b.company());
        assertThat(ids(new CompanyQuery(tag, null, true, false), me)).containsExactly(b.company());
        assertThat(ids(new CompanyQuery(tag, null, false, true), me)).containsExactly(a.company());
        assertThat(ids(new CompanyQuery(tag, null, false, true), lead)).isEmpty();
        var page = companies.search(new CompanyQuery(tag, null, false, false), lead, new PageQuery(2, 1));
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).hasSize(1);
        // 列表与详情里没有联系方式明文
        CompanyDetail d = companies.get(a.company(), me);
        ContactItem contact = d.contacts().getFirst();
        assertThat(contact.email()).isNotEqualTo(a.email()).contains("***");
        assertThat(contact.name()).doesNotContain("Buyer");
        assertThat(contact.verified()).isFalse();
        assertThat(contact.opportunityNo()).isEqualTo(a.no());
        assertThat(opportunities.get(a.no(), me).companyId()).isEqualTo(a.company());
    }

    // ---------------------------------------------------------------- 公司资料

    @Test
    void companyFieldsAreSavedWithOptimisticLocking() throws Exception {
        Case c = inquiry();
        Set<String> changed = tx(() -> companies.updateCompany(
                c.company(),
                new CompanyEdit(0, "Acme Gifts", "United States", "acme.example.com/about", "200 stores\n2 DCs"),
                me));
        assertThat(changed).containsExactlyInAnyOrder("website", "scaleNote");
        CompanyDetail d = companies.get(c.company(), me);
        assertThat(d.website()).isEqualTo("https://acme.example.com/about");
        assertThat(d.scaleNote()).isEqualTo("200 stores\n2 DCs");
        assertThat(d.version()).isEqualTo(1);
        failsWith(B2bError.B2B_CONFLICT, () -> tx(() -> companies.updateCompany(c.company(), edit("Stale"), me)));
        // 没有变化：不升版本
        assertThat(tx(() -> companies.updateCompany(
                        c.company(),
                        new CompanyEdit(
                                1,
                                "Acme Gifts",
                                "United States",
                                "https://acme.example.com/about",
                                "200 stores\n2 DCs"),
                        me)))
                .isEmpty();
        assertThat(companies.get(c.company(), me).version()).isEqualTo(1);
        for (String bad : List.of(
                "javascript:alert(1)",
                "javascript://acme.com/%0aalert(1)",
                "ftp://acme.com",
                "https://user@acme.com",
                "not a url",
                "localhost",
                "https://acme.com/" + "x".repeat(250))) {
            assertThatThrownBy(() -> tx(() -> companies.updateCompany(
                            c.company(), new CompanyEdit(1, "Acme Gifts", null, bad, null), me)))
                    .as(bad)
                    .isInstanceOfSatisfying(BizException.class, e -> {
                        assertThat(e.code()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code());
                        assertThat(e.details()).containsEntry("field", "website");
                    });
        }
        // 空的清掉
        tx(() -> companies.updateCompany(c.company(), new CompanyEdit(1, "Acme Gifts", "", " ", null), me));
        CompanyDetail cleared = companies.get(c.company(), me);
        assertThat(cleared.market()).isNull();
        assertThat(cleared.website()).isNull();
        assertThat(cleared.scaleNote()).isNull();

        // 两人同时改：只有一个成功
        List<Boolean> won = concurrently(2, i -> {
            try {
                tx(() -> companies.updateCompany(
                        c.company(), new CompanyEdit(2, "Acme " + i, null, null, null), i == 0 ? me : lead));
                return true;
            } catch (BizException e) {
                assertThat(e.code()).isEqualTo(B2bError.B2B_CONFLICT.code());
                return false;
            }
        });
        assertThat(won).containsExactlyInAnyOrder(true, false);
    }

    @Test
    void renamingMovesTheDedupKeyWithTheOldDomain() {
        String domain = "rename-" + uid() + ".com";
        Case c = inquiry("a." + uid() + "@" + domain, b -> b.company = "Old Name Inc.");
        // 去重键对得上的是第一位；后来挂进来的同事用别的域名也不影响
        jdbc.sql("UPDATE b2b_contact SET company_id = ? WHERE id = ?")
                .params(c.company(), inquiry().contact())
                .update();
        tx(() -> companies.updateCompany(c.company(), edit("New Name"), me));
        assertThat(inquiry("b." + uid() + "@" + domain, b -> b.company = "NEW NAME LLC")
                        .company())
                .isEqualTo(c.company());
        Case old = inquiry("c." + uid() + "@" + domain, b -> b.company = "Old Name");
        assertThat(old.company()).isNotEqualTo(c.company());
        // 只改大小写：键不变
        tx(() -> companies.updateCompany(c.company(), edit(version(c), "NEW Name"), me));
        assertThat(inquiry("d." + uid() + "@" + domain, b -> b.company = "new name")
                        .company())
                .isEqualTo(c.company());
        // 与另一家撞了：不自动合并
        failsWith(
                B2bError.B2B_COMPANY_EXISTS,
                () -> tx(() -> companies.updateCompany(old.company(), edit("New Name Ltd"), me)));
        assertThat(companies.get(old.company(), me).name()).isEqualTo("Old Name");

        // 免费邮箱的公司没有去重键，改名也没有
        Case free = inquiry("free." + uid() + "@gmail.com", b -> b.company = "Free Co");
        tx(() -> companies.updateCompany(free.company(), edit("Free Company Two"), me));
        assertThat(one("SELECT dedup_key FROM b2b_company WHERE id = ?", free.company())
                        .get("dedup_key"))
                .isNull();
    }

    // ---------------------------------------------------------------- 联系人更正与采纳

    @Test
    void contactCorrectionsKeepWhatIsNotGivenAndLeaveATrace() {
        Case c = inquiry(null, b -> {
            b.phone = "+1 415 555 0101";
            b.name = "Jane Buyer";
        });
        Case again = inquiry(c.email(), b -> {
            b.name = "Jane Corrected";
            b.phone = "+1 415 555 0202";
        });
        assertThat(diffs(again)).containsExactlyInAnyOrder("contactName", "phone");
        int v = contactVersion(c);
        assertThat(tx(() ->
                        companies.correctContact(c.contact(), new ContactEdit(v, "Jane Corrected", null, "zh"), me)))
                .containsExactlyInAnyOrder("name", "language");
        var plain = tx(() -> opportunities.reveal(c.no(), null, me));
        assertThat(plain.name()).isEqualTo("Jane Corrected");
        assertThat(plain.phone()).isEqualTo("+1 415 555 0101");
        assertThat(plain.email()).isEqualTo(c.email());
        // 与新资料一致的差异不再算差异
        assertThat(diffs(again)).containsExactly("phone");
        failsWith(
                B2bError.B2B_CONFLICT,
                () -> tx(() -> companies.correctContact(c.contact(), new ContactEdit(v, "Y", null, null), me)));
        assertThat(tx(() -> companies.correctContact(c.contact(), new ContactEdit(v + 1, null, "", null), me)))
                .containsExactly("phone");
        assertThat(tx(() -> opportunities.reveal(c.no(), null, me)).phone()).isNull();
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> companies.correctContact(c.contact(), new ContactEdit(v + 2, " ", null, null), me)));
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> companies.correctContact(c.contact(), new ContactEdit(v + 2, null, null, "fr"), me)));
        // 两条商机的时间线都有，只有动作与字段名
        for (String no : List.of(c.no(), again.no())) {
            assertThat(opportunities.get(no, me).timeline())
                    .filteredOn(t -> t.type().equals("CONTACT"))
                    .hasSize(2)
                    .allSatisfy(t -> {
                        assertThat(t.meta()).containsEntry("action", "PROFILE");
                        assertThat(t.note()).isNull();
                        assertThat(t.actor().staffId()).isEqualTo(me.staffId());
                    });
        }
    }

    @Test
    void adoptingADifferenceUpdatesTheProfileAndOnlyThatPart() {
        Case c = inquiry(null, b -> b.phone = "+1 415 555 0101");
        Case again = inquiry(c.email(), b -> {
            b.name = "Other Name";
            b.phone = "+1 415 555 0303";
            b.company = "Acme Holdings";
        });
        assertThat(diffs(again)).containsExactlyInAnyOrder("contactName", "phone", "company");
        int v = contactVersion(c);
        Set<ContactDiffField> nameAndPhone = EnumSet.of(ContactDiffField.CONTACT_NAME, ContactDiffField.PHONE);
        // 不是这位联系人的询盘、没有这项差异的询盘
        Case stranger = inquiry();
        failsWith(
                B2bError.B2B_NOT_FOUND,
                () -> tx(() -> companies.adoptDiff(c.contact(), v, stranger.inquiryNo(), nameAndPhone, me)));
        failsWith(
                B2bError.B2B_NOT_FOUND,
                () -> tx(() -> companies.adoptDiff(c.contact(), v, c.inquiryNo(), nameAndPhone, me)));
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> companies.adoptDiff(c.contact(), v, again.inquiryNo(), Set.of(), me)));
        failsWith(
                B2bError.B2B_CONFLICT,
                () -> tx(() -> companies.adoptDiff(c.contact(), v + 5, again.inquiryNo(), nameAndPhone, me)));

        assertThat(tx(() -> companies.adoptDiff(c.contact(), v, again.inquiryNo(), nameAndPhone, me)))
                .containsExactlyInAnyOrder("contactName", "phone");
        var plain = tx(() -> opportunities.reveal(c.no(), null, me));
        assertThat(plain.name()).isEqualTo("Other Name");
        assertThat(plain.phone()).isEqualTo("+1 415 555 0303");
        assertThat(plain.company()).isEqualTo("Acme Gifts");
        assertThat(diffs(again)).containsExactly("company");
        // 已采纳的再采纳
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> tx(() -> companies.adoptDiff(
                        c.contact(), v + 1, again.inquiryNo(), EnumSet.of(ContactDiffField.PHONE), me)));

        // 公司只有本人：改名，公司还是那一家
        tx(() -> companies.adoptDiff(c.contact(), v + 1, again.inquiryNo(), EnumSet.of(ContactDiffField.COMPANY), me));
        assertThat(companyOf(c.contact())).isEqualTo(c.company());
        assertThat(companies.get(c.company(), me).name()).isEqualTo("Acme Holdings");
        assertThat(diffs(again)).isEmpty();
        assertThat(one("SELECT contact_diff_cipher FROM b2b_inquiry WHERE inquiry_no = ?", again.inquiryNo())
                        .get("contact_diff_cipher"))
                .isNull();

        // 差异所在的商机不是自己的：未分派的先领取，别人的看不到
        Case third = inquiry(c.email(), b -> b.name = "Third Name");
        own(third, -1L);
        failsWith(
                B2bError.B2B_NOT_FOUND,
                () -> tx(() -> companies.adoptDiff(
                        c.contact(),
                        contactVersion(c),
                        third.inquiryNo(),
                        EnumSet.of(ContactDiffField.CONTACT_NAME),
                        me)));
        own(third, null);
        failsWith(
                B2bError.B2B_ACTION_NOT_ALLOWED,
                () -> tx(() -> companies.adoptDiff(
                        c.contact(),
                        contactVersion(c),
                        third.inquiryNo(),
                        EnumSet.of(ContactDiffField.CONTACT_NAME),
                        me)));
        tx(() -> companies.adoptDiff(
                c.contact(), contactVersion(c), third.inquiryNo(), EnumSet.of(ContactDiffField.CONTACT_NAME), lead));
    }

    @Test
    void adoptingACompanyDoesNotRenameTheColleaguesCompany() {
        String domain = "two-" + uid() + ".com";
        Case a = inquiry("a." + uid() + "@" + domain, b -> b.company = "Two People");
        Case b = inquiry("b." + uid() + "@" + domain, x -> x.company = "Two People");
        Case diff = inquiry(a.email(), x -> x.company = "Moved Elsewhere");
        tx(() -> companies.adoptDiff(
                a.contact(), contactVersion(a), diff.inquiryNo(), EnumSet.of(ContactDiffField.COMPANY), me));
        long moved = companyOf(a.contact());
        assertThat(moved).isNotEqualTo(a.company());
        assertThat(companies.get(moved, me).name()).isEqualTo("Moved Elsewhere");
        assertThat(companyOf(b.contact())).isEqualTo(a.company());
        assertThat(companies.get(a.company(), me).name()).isEqualTo("Two People");
        // 换了公司，商机两边都看得到（原公司按商机，新公司按联系人）
        assertThat(nos(companies.get(a.company(), me))).contains(a.no(), b.no());
        assertThat(nos(companies.get(moved, me))).contains(a.no());
    }

    @Test
    void adoptingWhileAnonymizingLeavesNothingBehind() throws Exception {
        for (int round = 0; round < 5; round++) {
            String marker = "Zq" + uid();
            Case c = inquiry();
            Case again = inquiry(c.email(), b -> b.name = marker + " Person");
            int v = contactVersion(c);
            concurrently(2, i -> {
                try {
                    if (i == 0) {
                        tx(() -> companies.adoptDiff(
                                c.contact(), v, again.inquiryNo(), EnumSet.of(ContactDiffField.CONTACT_NAME), lead));
                    } else {
                        tx(() -> privacy.anonymize(c.contact()));
                    }
                } catch (BizException e) {
                    // 输的一方
                    assertThat(e.code()).startsWith("B2B_");
                }
                return null;
            });
            tx(() -> privacy.anonymize(c.contact()));
            assertThat(everywhere(marker)).isEmpty();
            int version = contactVersion(c);
            failsWith(
                    B2bError.B2B_CONTACT_ANONYMIZED,
                    () -> tx(() ->
                            companies.correctContact(c.contact(), new ContactEdit(version, "Back", null, null), lead)));
            failsWith(
                    B2bError.B2B_CONTACT_ANONYMIZED,
                    () -> tx(() -> companies.correctEmail(c.contact(), version, "back@example.com", lead)));
        }
    }

    // ---------------------------------------------------------------- 更正邮箱

    @Test
    void correctingTheEmailEndsEverythingOfTheOldAddress() {
        Case c = inquiry();
        String confirm = token(mail(c.email(), c.inquiryNo()));
        ContactSession old = auth.consume(confirm);
        assertThat(contacts.sessionValid(c.contact(), old.sessionEpoch())).isTrue();
        // 又一封没用过的确认信、一个没用过的登录链接
        Case second = inquiry(c.email(), b -> b.name = "Jane Buyer");
        String unusedConfirm = token(mail(c.email(), second.inquiryNo()));
        auth.requestLink(c.email(), "en", "203.0.113.7");
        String unusedLogin = token(mail(c.email(), "sign-in"));

        String fresh = "fresh." + uid() + "@new-" + uid() + ".com";
        tx(() -> companies.correctEmail(c.contact(), contactVersion(c), " " + fresh.toUpperCase(Locale.ROOT), lead));

        assertThat(contacts.sessionValid(c.contact(), old.sessionEpoch())).isFalse();
        assertThat(contacts.isActive(c.contact())).isFalse();
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(unusedConfirm));
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(unusedLogin));
        // 询盘确认信补投：同一个令牌不会复活，也不会发到旧邮箱
        long inquiryId = ((Number) one("SELECT id FROM b2b_inquiry WHERE inquiry_no = ?", second.inquiryNo())
                        .get("id"))
                .longValue();
        tokens.issueConfirm(c.contact(), inquiryId, LocalDateTime.now(ZoneOffset.UTC));
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(unusedConfirm));

        // 新邮箱收到验证链接，刚发过登录链接的冷却不挡它
        String link = token(mail(fresh, "sign-in"));
        ContactSession now = auth.consume(link);
        assertThat(now.contactId()).isEqualTo(c.contact());
        assertThat(contacts.sessionValid(c.contact(), now.sessionEpoch())).isTrue();
        // 新邮箱验证之后，旧会话也不会复活
        assertThat(contacts.sessionValid(c.contact(), old.sessionEpoch())).isFalse();
        failsWith(B2bError.B2B_LINK_INVALID, () -> auth.consume(unusedLogin));

        // 旧邮箱再来提交：是另一位联系人
        Case stranger = inquiry(c.email(), b -> {});
        assertThat(stranger.contact()).isNotEqualTo(c.contact());
        assertThat(opportunities.get(c.no(), lead).timeline())
                .filteredOn(t -> t.type().equals("CONTACT"))
                .singleElement()
                .satisfies(t ->
                        assertThat(t.meta()).containsEntry("action", "EMAIL").containsEntry("fields", "email"));
        // 事件、时间线里没有新旧邮箱
        assertThat(jdbc.sql(
                                "SELECT SERIALIZED_EVENT FROM EVENT_PUBLICATION WHERE EVENT_TYPE LIKE '%ContactEmailChanged'")
                        .query(String.class)
                        .list())
                .isNotEmpty()
                .noneMatch(e -> e.contains(fresh) || e.contains(c.email()));
        assertThat(everywhere("b2b_opportunity_event", fresh)).isEmpty();
    }

    @Test
    void aTakenOrUnchangedAddressIsRefusedAndNothingChanges() throws Exception {
        Case a = inquiry();
        Case b = inquiry();
        int v = contactVersion(a);
        failsWith(
                B2bError.B2B_EMAIL_TAKEN,
                () -> tx(() -> companies.correctEmail(a.contact(), v, b.email().toUpperCase(Locale.ROOT), lead)));
        for (String bad : List.of(a.email(), "nope", "a@b", "")) {
            assertThatThrownBy(() -> tx(() -> companies.correctEmail(a.contact(), v, bad, lead)))
                    .as(bad)
                    .isInstanceOfSatisfying(BizException.class, e -> {
                        assertThat(e.code()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code());
                        assertThat(e.details()).containsEntry("field", "email");
                    });
        }
        failsWith(
                B2bError.B2B_CONFLICT,
                () -> tx(() -> companies.correctEmail(a.contact(), v + 1, "x." + uid() + "@example.com", lead)));
        assertThat(contactVersion(a)).isEqualTo(v);
        assertThat(tx(() -> opportunities.reveal(a.no(), null, lead)).email()).isEqualTo(a.email());
        // 原来的确认链接照常可用
        auth.consume(token(mail(a.email(), a.inquiryNo())));

        // 两位联系人同时改成同一个邮箱：只有一位成功
        String target = "target." + uid() + "@example.com";
        List<String> results = concurrently(2, i -> {
            Case c = i == 0 ? a : b;
            try {
                tx(() -> companies.correctEmail(c.contact(), contactVersion(c), target, lead));
                return "ok";
            } catch (BizException e) {
                return e.code();
            }
        });
        assertThat(results).containsOnlyOnce("ok");
        assertThat(results).containsAnyOf(B2bError.B2B_EMAIL_TAKEN.code(), B2bError.B2B_CONFLICT.code());
    }

    /** 更正与用旧链接登录同时发生：不论谁先，旧链接换来的会话最后都无效。 */
    @Test
    void signingInWithTheOldLinkWhileCorrectingNeverSurvives() throws Exception {
        for (int round = 0; round < 6; round++) {
            Case c = inquiry();
            String link = token(mail(c.email(), c.inquiryNo()));
            String fresh = "race." + uid() + "@race-" + uid() + ".com";
            List<ContactSession> sessions = concurrently(2, i -> {
                if (i == 0) {
                    try {
                        return auth.consume(link);
                    } catch (BizException e) {
                        assertThat(e.code()).isEqualTo(B2bError.B2B_LINK_INVALID.code());
                        return null;
                    }
                }
                for (int n = 0; ; n++) {
                    try {
                        tx(() -> companies.correctEmail(c.contact(), contactVersion(c), fresh, lead));
                        return null;
                    } catch (BizException e) {
                        // 登录升了版本：刷新重试
                        assertThat(e.code()).isEqualTo(B2bError.B2B_CONFLICT.code());
                        assertThat(n).isLessThan(5);
                    }
                }
            });
            auth.consume(token(mail(fresh, "sign-in")));
            ContactSession old = sessions.getFirst();
            if (old != null) {
                assertThat(contacts.sessionValid(c.contact(), old.sessionEpoch()))
                        .isFalse();
            }
        }
    }

    @Test
    void theCompanyKeyFollowsTheNewDomainOnlyWhenNobodyElseIsInIt() {
        String typo = "acmee-" + uid() + ".com";
        String real = "acme-" + uid() + ".com";
        Case c = inquiry("a." + uid() + "@" + typo, b -> b.company = "Follow Co");
        tx(() -> companies.correctEmail(c.contact(), contactVersion(c), "a." + uid() + "@" + real, lead));
        assertThat(inquiry("b." + uid() + "@" + real, b -> b.company = "Follow Co")
                        .company())
                .isEqualTo(c.company());
        // 现在有两个人：再更正不动去重键
        Object key = one("SELECT dedup_key FROM b2b_company WHERE id = ?", c.company())
                .get("dedup_key");
        tx(() -> companies.correctEmail(c.contact(), contactVersion(c), "a." + uid() + "@gmail.com", lead));
        assertThat(one("SELECT dedup_key FROM b2b_company WHERE id = ?", c.company())
                        .get("dedup_key"))
                .isEqualTo(key);

        // 撞到另一家：两家各自保留，这一家不再参与去重
        Case other = inquiry("x." + uid() + "@other-" + uid() + ".com", b -> b.company = "Follow Co");
        tx(() -> companies.correctEmail(other.contact(), contactVersion(other), "x." + uid() + "@" + real, lead));
        assertThat(companyOf(other.contact())).isEqualTo(other.company());
        assertThat(one("SELECT dedup_key FROM b2b_company WHERE id = ?", other.company())
                        .get("dedup_key"))
                .isNull();
    }

    @Test
    void emailDifferencesDisappearOnceTheAddressIsCorrected() {
        Case c = inquiry();
        auth.consume(token(mail(c.email(), c.inquiryNo())));
        String typed = "typed." + uid() + "@example.com";
        InquiryReceipt r = inquiries.submit(form(typed, b -> b.contactId = c.contact()));
        Case signedIn = of(r, typed);
        assertThat(signedIn.contact()).isEqualTo(c.contact());
        assertThat(diffs(signedIn)).containsExactly("email");
        tx(() -> companies.correctEmail(c.contact(), contactVersion(c), typed, lead));
        assertThat(diffs(signedIn)).isEmpty();
    }

    // ---------------------------------------------------------------- 匿名化

    @Test
    void anonymizingClearsWhatTheCompanyPagesWrote() {
        String marker = "Zq" + uid();
        String domain = "anon-" + uid() + ".com";
        Case c = inquiry("a." + uid() + "@" + domain, b -> b.company = marker + " Co");
        tx(() -> companies.updateCompany(
                c.company(),
                new CompanyEdit(
                        0,
                        marker + " Company",
                        marker + " market",
                        marker + ".example.com",
                        marker + " runs 20 stores"),
                me));
        Case colleagueOf = inquiry("b." + uid() + "@" + domain, b -> b.company = marker + " Company");
        assertThat(colleagueOf.company()).isEqualTo(c.company());
        tx(() -> companies.correctContact(
                c.contact(), new ContactEdit(contactVersion(c), marker + " Person", "+1 415 555 0777", null), me));
        // 公司还有同事在用：名称、网站留着；规模备注分不清写的是谁，清掉
        tx(() -> privacy.anonymize(c.contact()));
        CompanyDetail shared = companies.get(c.company(), lead);
        assertThat(shared.name()).isEqualTo(marker + " Company");
        assertThat(shared.website()).isNotNull();
        assertThat(shared.scaleNote()).isNull();
        assertThat(shared.contacts())
                .filteredOn(ContactItem::anonymized)
                .singleElement()
                .satisfies(x -> {
                    assertThat(x.name()).isNull();
                    assertThat(x.email()).isNull();
                    assertThat(x.editable()).isFalse();
                });
        assertThat(everywhere("555 0777")).isEmpty();

        tx(() -> privacy.anonymize(colleagueOf.contact()));
        assertThat(everywhere(marker)).isEmpty();
        CompanyDetail gone = companies.get(c.company(), lead);
        assertThat(gone.anonymized()).isTrue();
        assertThat(gone.editable()).isFalse();
        assertThat(gone.name()).isNull();
        assertThat(ids(new CompanyQuery(null, null, false, false), lead)).doesNotContain(c.company());
        failsWith(
                B2bError.B2B_CONTACT_ANONYMIZED,
                () -> tx(() -> companies.updateCompany(c.company(), edit(gone.version(), "Back"), lead)));
    }

    // ---------------------------------------------------------------- 辅助

    record Case(String no, String inquiryNo, long contact, long company, String email) {}

    Case inquiry() {
        return inquiry(null, b -> {});
    }

    Case inquiry(String email, Consumer<B2bInquiryIntegrationTest.Draft> change) {
        String address = email == null ? "buyer." + uid() + "@acme-" + uid() + ".com" : email;
        return of(inquiries.submit(form(address, change)), address);
    }

    Case of(InquiryReceipt r, String email) {
        Map<String, Object> q =
                one("SELECT contact_id, company_id FROM b2b_inquiry WHERE inquiry_no = ?", r.inquiryNo());
        return new Case(
                r.opportunityNo(),
                r.inquiryNo(),
                ((Number) q.get("contact_id")).longValue(),
                ((Number) q.get("company_id")).longValue(),
                email);
    }

    CompanyEdit edit(String name) {
        return edit(0, name);
    }

    CompanyEdit edit(int version, String name) {
        return new CompanyEdit(version, name, null, null, null);
    }

    void own(Case c, Long ownerId) {
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = ? WHERE opportunity_no = ?")
                .params(ownerId, c.no())
                .update();
    }

    List<Long> ids(CompanyQuery q, B2bViewer viewer) {
        return companies.search(q, viewer, new PageQuery(1, 100)).items().stream()
                .map(CompanyRow::companyId)
                .toList();
    }

    boolean found(Case c, B2bViewer viewer) {
        return ids(new CompanyQuery(null, null, false, false), viewer).contains(c.company());
    }

    CompanyRow row(String name, B2bViewer viewer, long company) {
        return companies
                .search(new CompanyQuery(name, null, false, false), viewer, new PageQuery(1, 100))
                .items()
                .stream()
                .filter(r -> r.companyId() == company)
                .findFirst()
                .orElseThrow();
    }

    static List<String> nos(CompanyDetail d) {
        return d.opportunities().stream()
                .map(CompanyAdminApi.OpportunityItem::opportunityNo)
                .toList();
    }

    List<String> diffs(Case c) {
        OpportunityDetail d = opportunities.get(c.no(), lead);
        return d.inquiries().stream()
                .filter(i -> i.inquiryNo().equals(c.inquiryNo()))
                .findFirst()
                .orElseThrow()
                .diffFields();
    }

    int v(String no) {
        return ((Number) one("SELECT version FROM b2b_opportunity WHERE opportunity_no = ?", no)
                        .get("version"))
                .intValue();
    }

    int version(Case c) {
        return ((Number) one("SELECT version FROM b2b_company WHERE id = ?", c.company())
                        .get("version"))
                .intValue();
    }

    int contactVersion(Case c) {
        return ((Number) one("SELECT version FROM b2b_contact WHERE id = ?", c.contact())
                        .get("version"))
                .intValue();
    }

    long companyOf(long contactId) {
        return ((Number) one("SELECT company_id FROM b2b_contact WHERE id = ?", contactId)
                        .get("company_id"))
                .longValue();
    }

    long staff(Long role) {
        return accounts.createAccount(new CreateAccountCommand(
                        "b2b." + uid() + "@staff.example.test", "Staff " + uid(), Set.of(role), 1L))
                .accountId();
    }

    List<String> everywhere(String needle) {
        List<String> hits = new ArrayList<>();
        for (String t : jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()"
                        + " AND (table_name LIKE 'b2b\\_%' OR table_name IN ('operation_log',"
                        + " 'notification_retry_payload', 'EVENT_PUBLICATION', 'notification_send_log'))")
                .query(String.class)
                .list()) {
            hits.addAll(everywhere(t, needle));
        }
        return hits;
    }

    List<String> everywhere(String table, String needle) {
        List<String> hits = new ArrayList<>();
        for (Map<String, Object> r : jdbc.sql("SELECT * FROM " + table).query().listOfRows()) {
            r.forEach((k, v) -> {
                String s = v instanceof byte[] b ? plainOrRaw(b) : String.valueOf(v);
                if (s.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT))) {
                    hits.add(table + "." + k);
                }
            });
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

    Map<String, Object> one(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query().singleRow();
    }

    <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(txManager).execute(s -> work.get());
    }

    void tx(Runnable work) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> work.run());
    }

    static String token(String text) {
        Matcher m = LINK.matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(2);
    }

    /** 等到这个地址收到主题含 subject 的信，返回正文。 */
    String mail(String address, String subject) {
        return await().atMost(WAIT)
                .pollInterval(Duration.ofMillis(200))
                .until(
                        () -> {
                            for (JsonNode m : get("/api/v1/search?limit=200&query="
                                            + URLEncoder.encode("to:\"" + address + "\"", StandardCharsets.UTF_8))
                                    .get("messages")) {
                                if (m.get("Subject").asString().contains(subject)) {
                                    return get("/api/v1/message/" + m.get("ID").asString())
                                            .get("Text")
                                            .asString();
                                }
                            }
                            return null;
                        },
                        Objects::nonNull);
    }

    JsonNode get(String path) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        return json.readTree(http.send(
                        HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                .body());
    }
}
