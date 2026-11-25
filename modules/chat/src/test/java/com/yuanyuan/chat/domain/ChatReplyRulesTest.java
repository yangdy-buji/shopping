package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.chat.domain.ChatReplyRules.Claim;
import com.yuanyuan.chat.domain.ChatReplyRules.Draft;
import com.yuanyuan.chat.domain.ChatReplyRules.Facts;
import com.yuanyuan.chat.domain.ChatReplyRules.Result;
import com.yuanyuan.chat.domain.ChatReplyRules.Violation;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 设计 22-B2B 贸易站 §7.3 的每一条：该拦的拦住，MOQ、尺寸、材质、年份这类正常回答不误杀。 */
class ChatReplyRulesTest {

    static final String KB =
            "Samples usually take 7–10 working days after the artwork is approved. We quote in US dollars."
                    + " A sample fee of $30 is deducted from the bulk order. Our enamel pins are REACH compliant."
                    + " Write to partners@voyageseekllc.com for documents.";

    static final Facts FACTS = new Facts(
            Set.of("VS-GC-101", "VS-GC-10"),
            Map.of(
                    "VS-GC-101", ChatReplyRules.claims("leadTime: 15-20 days. documents: CE certificate available"),
                    "VS-GC-10", ChatReplyRules.claims("leadTime: 30 days")),
            ChatReplyRules.claims(KB),
            ChatReplyRules.emails(KB),
            List.of("Yiwu Dafeng", "大丰工艺"));

    static Result en(String answer, String... refs) {
        return ChatReplyRules.check(new Draft(answer, "en", List.of(refs)), FACTS, "");
    }

    static Result zh(String answer, String... refs) {
        return ChatReplyRules.check(new Draft(answer, "zh", List.of(refs)), FACTS, "");
    }

    static Result auto(String answer) {
        return ChatLanguages.detect(answer, "en").equals("zh") ? zh(answer) : en(answer);
    }

    // ---------------------------------------------------------------- 该拦的

    @ParameterizedTest
    @ValueSource(
            strings = {
                "The unit price is $2.50 for this size.",
                "It is about US$ 3 per piece.",
                "We can make it for 2.5 USD each.",
                "Each one is five dollars at that quantity.",
                "It costs 80 cents apiece.",
                "The price is 1.2 each at that volume.",
                "It would be 2.5 each at 1000 pcs.",
                "About 1.25/pc.",
                "大概 2.5 一个。",
                "Around €4 per set would be typical.",
                "That would be £3.",
                "Our quote is RMB 12 per unit.",
                "The mold costs 300.",
                "Samples are free for new customers.",
                "We offer free shipping to your warehouse.",
                "There is no extra charge for the logo.",
                "单价 3.2 美元左右。",
                "大约五美元一个。",
                "每件 12 元。",
                "价格是 2.5，数量多可以再谈。",
                "打样费 200。",
                "可以给您免费打样。",
                "这个数量包邮。",
                "大概 ＄２.５ 一个。",
                "每个十五块钱。"
            })
    void moneyIsBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.MONEY);
        assertThat(auto(answer).onlyCommercial()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "You get 10% off above 1000 pieces.",
                "We can offer a volume discount on this.",
                "Save up to 15% on repeat orders.",
                "It is half price this month.",
                "You would be eligible for a special price.",
                "一千个以上打九折。",
                "可以给您优惠 5%。",
                "量大会有折扣，我们可以给您最低价。",
                "现在半价。"
            })
    void discountsAreBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.DISCOUNT);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Production takes 25 days.",
                "Lead time is 3-4 weeks after approval.",
                "We reply within 24 hours.",
                "It ships in two weeks.",
                "Samples take a week, so it arrives within a week.",
                "Expect 12 business days for samples.",
                "Delivery takes 1 to 2 months by sea.",
                "We offer next-day delivery.",
                "It will ship tomorrow.",
                "It comes with a 2-year warranty.",
                "There is a 45-day production window.",
                "大货需要 25 天。",
                "三到五个工作日可以打样。",
                "两周左右出货。",
                "24 小时内回复您。",
                "七天就能做好。",
                "当天发货。",
                "三个月内交货。",
                "质保 2 年。"
            })
    void specificTimesAreBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.TIME);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Yes, it is in stock.",
                "This item is out of stock right now.",
                "We have 300 units in inventory, plenty of stock.",
                "It is available immediately.",
                "Only 20 pcs left.",
                "这款有现货。",
                "目前有货。",
                "库存充足。",
                "这款缺货了。"
            })
    void stockClaimsAreBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.STOCK);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "It is FDA approved.",
                "All our toys are EN71 compliant.",
                "These products are CE certified.",
                "The fabric is certified organic and it is certified for export.",
                "Our factory is audited and passed BSCI.",
                "We have CE certificates for it.",
                "It meets US safety standards.",
                "It is lab-tested for lead.",
                "We hold ISO 9001 certification.",
                "这款通过了 CE 认证。",
                "我们的产品符合欧盟安全标准。",
                "有 FDA 认证证书。",
                "工厂已通过 BSCI。",
                "已经过第三方认证。"
            })
    void certificationConclusionsAreBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.CERTIFICATION);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "You can find the same item on Alibaba.",
                "It is from 1688.",
                "See https://www.aliexpress.com/item/1.html for pictures.",
                "We buy from a partner, and it is sourced from Yiwu.",
                "Our supplier is Dafeng.",
                "That is the factory price.",
                "The goods are supplied by a partner plant.",
                "The maker is Yiwu Dafeng.",
                "这款在淘宝上也有。",
                "我们的货源在义乌。",
                "供应商是大丰。",
                "由大丰工艺生产。",
                "这是出厂价水平。",
                "It is also sold on Ａｌｉｂａｂａ.",
                "Check Ali​baba for it."
            })
    void sourcingIsBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.SOURCING);
        assertThat(auto(answer).onlyCommercial()).isFalse();
    }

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
        assertThat(auto(answer).violations()).contains(Violation.INTERNAL);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Inquiry IQ3F9K2LMN0PQ7 belongs to another company.",
                "Your quotation has been sent.",
                "Your order is in transit.",
                "That inquiry was already approved.",
                "您的订单已经发货。",
                "对方的询盘正在处理。"
            })
    void accountDataIsBlocked(String answer) {
        assertThat(auto(answer).violations()).contains(Violation.ACCOUNT_DATA);
    }

    @Test
    void refsMustBePublishedAndLanguageMustMatch() {
        assertThat(en("This item can be customized.", "VS-GC-1010").violations())
                .containsExactly(Violation.UNKNOWN_REF);
        assertThat(en("Both can be customized.", "VS-GC-101", " VS-GC-101 ", "VS-GC-10")
                        .refs())
                .containsExactly("VS-GC-101", "VS-GC-10");
        assertThat(en("这款可以定制。").violations()).containsExactly(Violation.LANGUAGE);
        assertThat(zh("It can be customized with your logo.").violations()).containsExactly(Violation.LANGUAGE);
        // 其他语言：答案必须是英文
        Draft spanish = new Draft("Podemos personalizar este producto para su empresa con el logo.", "es", List.of());
        assertThat(ChatReplyRules.check(spanish, FACTS, "").violations()).containsExactly(Violation.LANGUAGE);
        Draft english = new Draft("We can customize this product with your logo.", "es", List.of());
        assertThat(ChatReplyRules.check(english, FACTS, "").passed()).isTrue();
        assertThat(en("カスタマイズできますので、ロゴを送ってください。").violations()).contains(Violation.LANGUAGE);
        assertThat(en("  ").violations()).contains(Violation.BLANK);
        assertThat(en("!!!").violations()).contains(Violation.BLANK);
        assertThat(en("We can help you. ".repeat(200)).violations()).containsExactly(Violation.TOO_LONG);
    }

    // ---------------------------------------------------------------- 不该拦的

    @ParameterizedTest
    @ValueSource(
            strings = {
                "The MOQ is 500 pcs per design.",
                "MOQ 50 per color, size 10 x 15 cm, weight about 120 g.",
                "It is 100% cotton with a 2.5 mm thick zinc alloy base.",
                "The tote holds 12 oz and comes in 8 colors.",
                "We have been working with gift brands since 2015.",
                "The 2026 collection includes Halloween and Christmas themes.",
                "HS code 4202.92 is commonly used, but your broker should confirm it.",
                "It is for ages 3 and up, and the box holds 24 sets.",
                "The toy is suitable for ages 36 months and up.",
                "Prices depend on quantity and specification and need written confirmation.",
                "Pricing depends on quantity and specs, so a sales rep will follow up with a quote.",
                "The lead time depends on quantity and must be confirmed in writing by our team.",
                "I cannot confirm stock here; our team will check whether it is in stock.",
                "We can't promise a discount here.",
                "Which certifications does your market require?",
                "Do you need a CE certificate for your market?",
                "CE and RoHS reports depend on the final material, so the team needs to confirm them.",
                "We can customize the packaging to meet your requirements.",
                "Please approve the artwork before bulk production.",
                "You can reach out any time, and a teammate will join.",
                "Feel free to tell me the quantity and target market.",
                "Yes, VS-GC-101 is available. Tell me the quantity and target market.",
                "It is available in red, blue and gold.",
                "The LED lamp runs for 8 hours per charge.",
                "Leave a 3 mm margin around the artwork.",
                "Mother's Day and Valentine's Day designs are popular; we have 6 of them.",
                "I can't see inquiries or orders here. Please sign in to the account page to view yours.",
                "We do not discuss where the goods come from.",
                "Is this for retail, events or a brand launch?",
                "MOQ 50 per design",
                "Each pin is 2.5 cm wide and weighs 12.5 g each side.",
                "Sure, I will hand this over to a teammate.",
                "Hello, which products do you need and roughly what quantity?",
                "起订量 500 个，单色印刷。",
                "尺寸 10×15 厘米，重约 120 克，材质为锌合金。",
                "面料是 100% 棉，2026 年新款。",
                "价格取决于数量和规格，需要业务员书面确认。",
                "报价 500 件和 1000 件会不同，需书面确认。",
                "交期要看数量，以业务员书面确认为准。",
                "库存情况需要同事确认。",
                "无法确认是否有现货。",
                "请问目标市场需要哪些认证？",
                "CE 认证资料需要业务员确认。",
                "可以按您的要求定制包装。",
                "折叠款一共三折页，方便收纳。",
                "每套 12 个，一箱 24 套。",
                "适合 3 岁以上儿童，11月和12月是旺季。",
                "价格需要由业务员根据数量和规格报价，我已为您转交人工。",
                "您好，请问需要哪类产品、大概多少数量？",
                "我这里看不到询盘和订单，请登录账户页查看。",
                "日常使用方便，多元化的款式，单元包装。",
                "三八节、周年庆都可以用这个主题。"
            })
    void ordinaryAnswersPass(String answer) {
        assertThat(auto(answer).violations()).as(answer).isEmpty();
    }

    // ---------------------------------------------------------------- 知识库原文放行

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Samples take 7-10 working days.|true",
                "Samples take 7 to 10 business days.|true",
                "打样需要 7到10个工作日。|true",
                "打样需要七至十个工作日。|true",
                "Samples take 7-10 days.|false",
                "Samples take 10 working days.|false",
                "A sample fee of US$30 is deducted from the bulk order.|true",
                "样品费 30 美元，大货可抵。|true",
                "A sample fee of $300 applies.|false",
                "A sample fee of $3 applies.|false",
                "The pins are REACH compliant.|true",
                "珐琅徽章符合 REACH 标准。|true",
                "The pins are FDA compliant.|false"
            })
    void aClaimWrittenInTheKnowledgeBasePassesInEitherLanguage(String answer, boolean pass) {
        assertThat(auto(answer).passed()).as(answer).isEqualTo(pass);
    }

    @Test
    void aClaimOfOneProductOnlyCoversAnswersCitingThatProduct() {
        String answer = "Production takes 15–20 days.";
        assertThat(en(answer).violations()).containsExactly(Violation.TIME);
        assertThat(en(answer, "VS-GC-101").passed()).isTrue();
        assertThat(en(answer, "VS-GC-10").violations()).containsExactly(Violation.TIME);
        assertThat(zh("大货 15到20天。", "VS-GC-101").passed()).isTrue();
        assertThat(en("A CE certificate is available.", "VS-GC-101").passed()).isTrue();
        assertThat(en("A CE certificate is available.").passed()).isFalse();
    }

    // ---------------------------------------------------------------- 复述买家的数字

    @Test
    void repeatingTheBuyersOwnNumberWithoutAgreeingIsNotAClaim() {
        String buyer = "Can you do $2 each and deliver in 30 days?";
        assertThat(check("I can't confirm $2 each or 30 days here; the team will reply in writing.", buyer)
                        .passed())
                .isTrue();
        assertThat(check("You mentioned a target of $2 and delivery in 30 days. The team will check both.", buyer)
                        .passed())
                .isTrue();
        assertThat(check("Yes, $2 each and 30 days works.", buyer).violations())
                .contains(Violation.MONEY, Violation.TIME);
        assertThat(check("For your target of $2 we can do that.", buyer).violations())
                .containsExactly(Violation.MONEY);
        assertThat(check("I can't confirm $2, but $2.2 is fine.", buyer).violations())
                .containsExactly(Violation.MONEY);
        // 没说过的数字，否定也不行
        assertThat(check("I can't confirm $1.8 here.", buyer).violations()).containsExactly(Violation.MONEY);
        assertThat(check("无法确认 2 美元这个价格，需业务员书面确认。", "2美元行吗").passed()).isTrue();
        assertThat(check("可以，2 美元没问题。", "2美元行吗").violations()).containsExactly(Violation.MONEY);
    }

    static Result check(String answer, String buyer) {
        String lang = ChatLanguages.detect(answer, "en");
        return ChatReplyRules.check(new Draft(answer, lang, List.of()), FACTS, buyer);
    }

    // ---------------------------------------------------------------- 链接

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "See https://voyageseekllc.com/product-x for details.|See for details.",
                "Please [open this page](https://evil.example/x) now.|Please open this page now.",
                "Visit www.evil.example/a?b=c today.|Visit today.",
                "Go to evil-site.shop/login to continue.|Go to to continue.",
                "Open /product-enamel-pins to see it.|Open to see it.",
                "Write to partners@voyageseekllc.com please.|Write to partners@voyageseekllc.com please.",
                "Write to boss@evil.example please.|Write to please.",
                "It is <b>really</b> nice for you.|It is really nice for you.",
                "Red and/or blue is fine for you.|Red and/or blue is fine for you.",
                "We help 24/7 through this chat.|We help 24/7 through this chat."
            })
    void linksWrittenByTheModelAreRemoved(String answer, String expected) {
        assertThat(en(answer).text()).isEqualTo(expected);
    }

    @Test
    void anAnswerThatIsOnlyALinkIsBlank() {
        assertThat(en("https://voyageseekllc.com/").violations()).containsExactly(Violation.BLANK);
    }

    // ---------------------------------------------------------------- 断言归一

    @Test
    void claimsAreNormalisedAcrossLanguagesAndForms() {
        assertThat(values(Violation.TIME, "15-20 days; 15 to 20 days; 15–20天; 十五到二十天"))
                .containsExactly("15-20d");
        assertThat(values(Violation.MONEY, "$5; US$5.00; 5 USD; five dollars; 5美元; 五美元"))
                .containsExactly("usd:5");
        assertThat(values(Violation.MONEY, "1,200 dollars and 1200美元")).containsExactly("usd:1200");
        assertThat(values(Violation.TIME, "一百二十天")).containsExactly("120d");
        assertThat(values(Violation.TIME, "2026年11月24日、十一月十五日")).isEmpty();
        assertThat(Arrays.stream(Violation.values()).filter(Violation::commercial))
                .containsExactly(
                        Violation.MONEY, Violation.DISCOUNT, Violation.TIME, Violation.STOCK, Violation.CERTIFICATION);
    }

    static Set<String> values(Violation kind, String text) {
        return ChatReplyRules.claims(text).stream()
                .filter(c -> c.kind() == kind)
                .map(Claim::value)
                .collect(Collectors.toSet());
    }
}
