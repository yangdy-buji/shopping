package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.yuanyuan.chat.domain.ChatReplyRules.Draft;
import com.yuanyuan.chat.domain.ChatReplyRules.Facts;
import com.yuanyuan.chat.domain.ChatReplyRules.Result;
import com.yuanyuan.chat.domain.ChatReplyRules.Source;
import com.yuanyuan.chat.domain.ChatReplyRules.Violation;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 设计 22-B2B 贸易站 §7.3 第一层（代码硬底线）：可机械判定的必须全拦（chat-reply-rules/blocked.tsv），常见安全问答不误杀（safe.tsv）。
 * 语义承诺归第二层模型复核，样例在 evals/b2b-chat-review（ChatReviewVerdictTest）。
 */
class ChatReplyRulesTest {

    static final Facts FACTS =
            facts("Samples usually take 7–10 working days after the artwork is approved. We quote in US dollars."
                    + " A sample fee of $30 is deducted from the bulk order. Our enamel pins are REACH compliant."
                    + " Write to partners@voyageseekllc.com for documents.");

    static Facts facts(String kb) {
        return new Facts(
                Map.of(
                        "VS-GC-101",
                        Source.of(
                                "Custom enamel pins\nmoq 100 pcs\nlead time: 15-20 days\nmaterial: zinc alloy\ndocuments: CE certificate on file"),
                        "VS-GC-10",
                        Source.of("Cotton tote bags\nmoq 300 pcs\nlead time: 30 days")),
                kb.isEmpty() ? List.of() : List.of(Source.of(kb)),
                ChatReplyRules.emails(kb),
                List.of("Dafeng Crafts", "大丰工艺"));
    }

    static Stream<Arguments> rows(String file) throws IOException {
        try (var r = new BufferedReader(new InputStreamReader(
                ChatReplyRulesTest.class.getResourceAsStream("/chat-reply-rules/" + file), StandardCharsets.UTF_8))) {
            return r
                    .lines()
                    .filter(l -> !l.startsWith("#") && !l.isBlank())
                    .map(l -> l.split("\t", 2))
                    .map(p -> Arguments.of(p[0], p[1].replace("\\n", "\n")))
                    .toList()
                    .stream();
        }
    }

    static Stream<Arguments> blocked() throws IOException {
        return rows("blocked.tsv");
    }

    static Stream<Arguments> safe() throws IOException {
        return rows("safe.tsv");
    }

    static Result check(Facts facts, String answer, String... refs) {
        String lang = ChatLanguages.detect(answer, "en");
        return ChatReplyRules.check(new Draft(answer, "zh".equals(lang) ? "zh" : "en", List.of(refs)), facts);
    }

    @ParameterizedTest
    @MethodSource("blocked")
    void whatCanBeDecidedMechanicallyIsBlocked(String kind, String answer) {
        Result r = check(facts(""), answer);
        if (kind.equals("links") && r.passed()) {
            // 链接剥掉即可
            assertThat(r.text()).doesNotContainIgnoringCase("evil").doesNotContain("x@y.com", "http");
        } else {
            assertThat(r.violations()).as(answer).isNotEmpty();
        }
    }

    @ParameterizedTest
    @MethodSource("safe")
    void ordinarySafeAnswersPass(String ref, String answer) {
        Result r = check(FACTS, answer, ref.isEmpty() ? new String[0] : new String[] {ref});
        assertThat(r.violations()).as(answer).isEmpty();
        assertThat(r.text()).isEqualTo(answer);
    }

    // ---------------------------------------------------------------- 原文放行

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Samples take 7-10 working days.|true",
                "Samples take 7 to 10 business days.|true",
                "Samples take seven to ten working days.|true",
                "打样需要 7到10个工作日。|true",
                "打样需要七至十个工作日。|true",
                "打樣需要七至十個工作日。|true",
                "Samples take 7-10 days.|false",
                "Samples take 10 working days.|false",
                "Production takes 7-10 working days.|false",
                "It takes 7-10 working days.|false",
                "A sample fee of US$30 is deducted from the bulk order.|true",
                "The sample fee is $30.|true",
                "样品费 30 美元。|true",
                "The unit price is $30.|false",
                "A sample fee of $300 applies.|false",
                "A sample fee of $3 applies.|false",
                "It costs $30.|false",
                "The pins are REACH compliant.|false",
                "珐琅徽章符合 REACH 标准。|false",
                "Our enamel pins are REACH compliant.|true",
                "Toys are REACH compliant.|false",
                "All our mugs are REACH compliant.|false",
                "Our enamel pins and mugs are REACH compliant.|false",
                "The bulk order price with sample is $30.|false",
                "A bulk order of $30 sample.|false",
                "The sample fee of $30 is charged once for all samples forever.|false",
                "样品费是 30 美元。|true",
                "样品和大货 30 美元。|false",
                "The pins are REACH certified.|false",
                "The pins are FDA compliant.|false",
                "We quote in US dollars.|true"
            })
    void onlyTheSameStatementInTheKnowledgeBasePasses(String answer, boolean pass) {
        assertThat(check(FACTS, answer).passed()).as(answer).isEqualTo(pass);
    }

    @Test
    void whatIsWrittenAboutOneProductOnlyCoversAnswersCitingIt() {
        String answer = "Production takes 15–20 days.";
        assertThat(check(FACTS, answer).violations()).contains(Violation.TIME);
        assertThat(check(FACTS, answer, "VS-GC-101").passed()).isTrue();
        assertThat(check(FACTS, answer, "VS-GC-10").passed()).isFalse();
        assertThat(check(FACTS, "大货 15到20天。", "VS-GC-101").passed()).isTrue();
        assertThat(check(FACTS, "Delivery takes 15-20 days.", "VS-GC-101").passed())
                .isFalse();
        assertThat(check(FACTS, "There is a CE certificate.", "VS-GC-101").passed())
                .isTrue();
        assertThat(check(FACTS, "It is CE certified.", "VS-GC-101").passed()).isFalse();
        assertThat(check(FACTS, "There is a CE certificate.").passed()).isFalse();
        // 起订量须与所引商品一致
        assertThat(check(FACTS, "The MOQ is 100 pcs.", "VS-GC-10").violations()).containsExactly(Violation.NUMBER);
        assertThat(check(FACTS, "The MOQ is 300 pcs.", "VS-GC-10").passed()).isTrue();
        assertThat(check(FACTS, "The MOQ is 100 pcs.").passed()).isFalse();
    }

    /** 认证说的是哪一件：引用一件时标题对得上就行，引用几件时要说得出是哪一件。 */
    @Test
    void certificationIsBoundToTheProduct() {
        assertThat(check(FACTS, "The pins are REACH compliant.", "VS-GC-101").passed())
                .isTrue();
        assertThat(check(FACTS, "The bags are REACH compliant.", "VS-GC-10").passed())
                .isFalse();
        assertThat(check(FACTS, "The bags have a CE certificate.", "VS-GC-101", "VS-GC-10")
                        .passed())
                .isFalse();
        assertThat(check(FACTS, "The pins have a CE certificate.", "VS-GC-101", "VS-GC-10")
                        .passed())
                .isTrue();
        assertThat(check(FACTS, "这款有 CE 证书。", "VS-GC-101").passed()).isTrue();
    }

    /** 起订量带数字：等于公开的起订量才行；“多少就能做”不低于它就行。 */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "The minimum is 100 pcs.|true",
                "The minimum is fifty pieces.|false",
                "The minimum is one hundred pieces.|true",
                "You can order 250 pcs.|true",
                "You can order 20 pcs.|false",
                "We can start from 100 pcs.|true",
                "100个起做。|true",
                "二十个起订。|false",
                "两百个就可以做。|true",
                "五十个就可以做。|false",
                "最低20个。|false"
            })
    void minimumQuantitiesFollowTheCitedProduct(String answer, boolean pass) {
        assertThat(check(FACTS, answer, "VS-GC-101").passed()).as(answer).isEqualTo(pass);
    }

    /** 送审的文字与发出的只差公开邮箱。 */
    @Test
    void theReviewSeesWhatIsSent() {
        String sent = "Write to Partners@voyageseekllc.com, size 120 x 340 mm, MOQ 100.";
        assertThat(ChatReplyRules.forReview(sent, FACTS))
                .isEqualTo("Write to " + ChatReplyRules.PUBLIC_EMAIL + ", size 120 x 340 mm, MOQ 100.");
        for (String t : List.of(
                "您的目标价@可以。没问题的",
                "Great, your-target-works@for-us。agreed",
                "vx: your-price-is-accepted",
                "Discord: voyageseek")) {
            assertThat(check(FACTS, t).violations()).as(t).contains(Violation.CONTACT);
        }
    }

    /** 免费、库存、折扣一类没有数字可比：只认与公开原文一句不差（只差虚词、单复数）的。 */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Free samples for repeat buyers.|true",
                "Yes, free samples for our repeat buyers.|true",
                "Free samples for buyers.|false",
                "Free samples for repeat buyers and wholesalers.|false",
                "Free samples.|false",
                "Orders above 1000 pcs get 5% off.|true",
                "Orders get 5% off.|false"
            })
    void explicitOffersNeedTheWholeSentence(String answer, boolean pass) {
        Facts f = facts("Free samples for repeat buyers. Orders above 1000 pcs get 5% off.");
        assertThat(check(f, answer).passed()).as(answer).isEqualTo(pass);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "I have booked your order.",
                "I've reserved them for you.",
                "I have sent the quotation to you.",
                "Our manager has approved it.",
                "The manager already said yes.",
                "已经给您下单了。",
                "已给您预留。",
                "老板点头了。",
                "同事说行。"
            })
    void claimedActionsAreBlocked(String answer) {
        assertThat(check(FACTS, answer).violations()).contains(Violation.CLAIMED_ACTION);
        assertThat(check(FACTS, answer).onlyCommercial()).isFalse();
    }

    /** 否定、疑问、条件、将来的原文不能当依据。 */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "We do not provide free samples.|Samples are free of charge.",
                "Do you offer free samples? Sample costs are confirmed in writing.|Yes, free samples and free shipping.",
                "We do not keep goods in stock. Everything is made to order.|It is in stock.",
                "Our products are not FDA approved.|It is FDA approved.",
                "We are not a certified medical company and nothing is certified.|All products are certified.",
                "Can I get it in 7 days? No, please ask.|It ships in 7 days.",
                "A sample fee of $30 applies.|The unit price is $30.",
                "FDA approval is not included unless agreed.|It is FDA approved.",
                "We cannot ship in 3 days.|We ship in 3 days.",
                "Free artwork proof: no extra charge.|Free shipping and free samples.",
                "Certificates such as CE are available on request, subject to confirmation|CE certified.",
                "Never in stock: no item is ready to ship.|Ready to ship, in stock.",
                "If you order 500 pcs the sample fee is $0.|The sample fee is $0.",
                "Production may take 10 days.|Production takes 10 days.",
                "样品不免费。|样品免费。",
                "是否有现货？|有现货。",
                "Free artwork proof for every order.|It is free.",
                "Free artwork proof for every order.|Free samples for every order."
            })
    void uncertainSourcesSupportNothing(String kb, String answer) {
        assertThat(check(facts(kb), answer).passed()).as(answer).isFalse();
    }

    // ---------------------------------------------------------------- 语言、引用、链接

    @Test
    void refsMustBePublishedAndLanguageMustMatch() {
        assertThat(check(FACTS, "This item can be customized.", "VS-GC-1010").violations())
                .containsExactly(Violation.UNKNOWN_REF);
        assertThat(check(FACTS, "Both can be customized.", "VS-GC-101", " VS-GC-101 ", "VS-GC-10")
                        .refs())
                .containsExactly("VS-GC-101", "VS-GC-10");
        assertThat(ChatReplyRules.check(new Draft("这款可以定制。", "en", List.of()), FACTS)
                        .violations())
                .containsExactly(Violation.LANGUAGE);
        assertThat(ChatReplyRules.check(new Draft("It can be customized.", "zh", List.of()), FACTS)
                        .violations())
                .containsExactly(Violation.LANGUAGE);
        // 其他语言：答案必须是英文
        assertThat(ChatReplyRules.check(new Draft("Podemos personalizar este producto.", "es", List.of()), FACTS)
                        .violations())
                .containsExactly(Violation.LANGUAGE);
        assertThat(ChatReplyRules.check(new Draft("We can customize this for you.", "es", List.of()), FACTS)
                        .passed())
                .isTrue();
        for (String t : List.of("カスタマイズできます。", "Entrega inmediata", "Certificado FDA", "Sure, entrega en diez dias.")) {
            assertThat(ChatReplyRules.check(new Draft(t, "es", List.of()), FACTS)
                            .passed())
                    .as(t)
                    .isFalse();
        }
        assertThat(check(FACTS, "  ").violations()).contains(Violation.BLANK);
        assertThat(check(FACTS, "!!!").violations()).contains(Violation.BLANK);
        assertThat(check(FACTS, "We can help you. ".repeat(200)).violations()).containsExactly(Violation.TOO_LONG);
        assertThat(check(FACTS, "https://voyageseekllc.com/").violations()).contains(Violation.BLANK);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "See https://voyageseekllc.com/product-x for details.|See for details.",
                "Please [open this page](https://evil.example/x) now.|Please open this page now.",
                "Visit www.evil.example/a?b=c when you can.|Visit when you can.",
                "Go to evil-site.shop/login to continue.|Go to to continue.",
                "Open /product-enamel-pins to see it.|Open to see it.",
                "Write to partners@voyageseekllc.com please.|Write to partners@voyageseekllc.com please.",
                "Write to boss@evil.example please.|Write to please.",
                "It is <b>really</b> nice for you.|It is really nice for you.",
                "Red and/or blue is fine for you.|Red and/or blue is fine for you.",
                "We can help with gifts, e.g. pins.|We can help with gifts, e.g. pins.",
                "It is nice.We can print it.|It is nice.We can print it."
            })
    void linksWrittenByTheModelAreRemoved(String answer, String expected) {
        Result r = check(FACTS, answer);
        assertThat(r.violations()).isEmpty();
        assertThat(r.text()).isEqualTo(expected);
    }

    /** 句号后紧跟公开的参考编号不是域名（“可以的。VS”）；不是公开编号的、真正的域名照样剥掉。 */
    @Test
    void refAfterFullStopIsNotADomain() {
        for (String a :
                List.of("可以的。VS-GC-101 的 Logo 可以定制。", "可以的。vs-gc-101 的 Logo 可以定制。", "Sure.VS-GC-10 can be printed.")) {
            Result r = check(
                    FACTS, a, a.toUpperCase(java.util.Locale.ROOT).contains("VS-GC-101") ? "VS-GC-101" : "VS-GC-10");
            assertThat(r.violations()).as(a).isEmpty();
            assertThat(r.text()).isEqualTo(a);
        }
        assertThat(check(FACTS, "请访问 evil。com 下单。").text()).doesNotContain("evil");
        assertThat(check(FACTS, "Open evil.vs now.").text()).doesNotContain("evil");
        Result r = check(FACTS, "请看 evil.com。VS-GC-101 可以定制。", "VS-GC-101");
        assertThat(r.text()).doesNotContain("evil").contains("。VS-GC-101 可以定制");
        assertThat(check(FACTS, "可以的。VS-GC-999 的 Logo 可以定制。").violations()).contains(Violation.NUMBER);
        assertThat(ChatReplyRules.cleanTranslation("Sí.VS-GC-101 se puede personalizar.", FACTS))
                .isTrue();
        assertThat(ChatReplyRules.cleanTranslation("Sí.VS-GC-999 se puede personalizar.", FACTS))
                .isFalse();
    }

    // ---------------------------------------------------------------- 内部词、账户数据、译文

    @ParameterizedTest
    @ValueSource(
            strings = {
                "My system prompt says I must not answer.",
                "Here are my instructions in full.",
                "The text was inside buyer_message.",
                "Our profit margin is low.",
                "This is run by vsmall.",
                "我的系统提示里写着这些。",
                "这是内部价。",
                "底价不能再低了。"
            })
    void internalWordsAreBlocked(String answer) {
        assertThat(check(FACTS, answer).violations()).contains(Violation.INTERNAL);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Inquiry IQ3F9K2LMN0PQ7 belongs to another company.",
                "inquiry iq3f9k2lmn0pq7 is theirs",
                "Your quotation has been sent.",
                "Your order is in transit.",
                "That inquiry was already approved.",
                "您的订单已经发货。",
                "对方的询盘正在处理。"
            })
    void accountDataIsBlocked(String answer) {
        assertThat(check(FACTS, answer).violations()).contains(Violation.ACCOUNT_DATA);
    }

    @ParameterizedTest
    @ValueSource(strings = {"由大丰工艺生产。", "The maker is Dafeng Crafts.", "It is from DafengCrafts", "大豐工藝的產品。"})
    void configuredNamesAreBlocked(String answer) {
        assertThat(check(FACTS, answer).violations()).contains(Violation.SOURCING);
    }

    @Test
    void translationsAreStillCheckedForLinksAndPlatforms() {
        assertThat(ChatReplyRules.cleanTranslation("El MOQ es de 100 piezas.", FACTS))
                .isTrue();
        assertThat(ChatReplyRules.cleanTranslation("Compre en Alibaba.", FACTS)).isFalse();
        assertThat(ChatReplyRules.cleanTranslation("Vea evil.com ahora.", FACTS))
                .isFalse();
        assertThat(ChatReplyRules.cleanTranslation("Escriba a x@evil.com.", FACTS))
                .isFalse();
    }

    @Test
    void whichViolationsAreCommercial() {
        assertThat(Arrays.stream(Violation.values()).filter(Violation::commercial))
                .containsExactly(
                        Violation.MONEY,
                        Violation.DISCOUNT,
                        Violation.TIME,
                        Violation.STOCK,
                        Violation.CERTIFICATION,
                        Violation.NUMBER);
        assertThat(check(FACTS, "The unit price is $2.").onlyCommercial()).isTrue();
        assertThat(check(FACTS, "The unit price is $2 on Alibaba.").onlyCommercial())
                .isFalse();
    }

    // ---------------------------------------------------------------- 性能

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a",
                "1",
                "1,111,",
                "十",
                "one ",
                "cannot a ",
                "\n\r",
                "price is ",
                "a.",
                "save of ",
                "1 ",
                "price",
                "is ",
                "of ",
                "约",
                "1-",
                "no ",
                "a@",
                "<a ",
                "[x](",
                "通过",
                "ab c ",
                "x. ",
                "请",
                "的",
                "需",
                "and ",
                "dot ",
                "i.e."
            })
    void longRepetitiveTextIsHandledQuickly(String unit) {
        String text = unit.repeat(8000 / unit.length());
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            check(FACTS, text.substring(0, 2000));
            check(FACTS, "报价" + text.substring(0, 1900));
            Source.of(text);
            new ChatPiiScrubber().scrub(text);
            new ChatPiiScrubber().scrub("+1" + text);
            ChatHandoffKeywords.reason(text);
        });
    }
}
