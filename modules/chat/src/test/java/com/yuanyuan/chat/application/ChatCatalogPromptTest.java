package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.chat.api.ChatKnowledgeSource.Item;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Knowledge;
import com.yuanyuan.chat.domain.ChatReplyRules;
import com.yuanyuan.chat.domain.ChatReplyRules.Draft;
import com.yuanyuan.chat.domain.ChatReplyRules.Facts;
import com.yuanyuan.chat.domain.ChatReplyRules.Result;
import com.yuanyuan.chat.domain.ChatReplyRules.Violation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 用站点目录里 VS-GC-101（定制珐琅徽章套装）的真实公开原文（英文精简字段，见 B2bChatKnowledge）做检查依据。 */
class ChatCatalogPromptTest {

    static final Item PINS = new Item(
            "VS-GC-101",
            "enamel-pins",
            Map.of("en", "Custom enamel pin set", "zh", "定制珐琅徽章套装"),
            Map.of(
                    "category", "gifts-crafts",
                    "summary", "Playful pastel pins for brands, events and merch.",
                    "description",
                            "Hard enamel lapel pins in fun shapes with glossy pastel colors and gold outlines — popular for brand merch, school events and collectible sets.",
                    "useCases", "Brand merch, events, schools, fan communities",
                    "highlights",
                            "Any shape or artwork can be quoted; Glossy enamel with metal outline; Works on jackets, bags and lanyards; Gift card or blister packaging available",
                    "specs",
                            "Material: Iron / zinc alloy, hard enamel; Size: 25–50 mm per design; Plating: Gold, silver or black nickel; Backing: Butterfly clutch; safety pin option; Logo: Your artwork, any shape; Packing: Opp bag, gift card or blister",
                    "customization", "Shape, colors, plating, backing and packaging",
                    "customOptions", "Custom shape and colour; Plating & backing options; Individual or set packing"));

    static final Facts FACTS = new ChatCatalogPrompt(new Knowledge("v", List.of(PINS), List.of())).facts(List.of());

    static Result check(String answer) {
        String lang = answer.matches("(?s).*\\p{IsHan}.*") ? "zh" : "en";
        return ChatReplyRules.check(new Draft(answer, lang, List.of("VS-GC-101")), FACTS);
    }

    /** staging 2026-11-26「VS-GC-101 可以印我们公司的 Logo 吗？」：句号后紧跟编号，曾被当成域名“可以的。VS”剥掉，剩下“-GC-101”判 NUMBER。 */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "可以的。VS-GC-101 的 Logo 可以按您的图稿做成任意造型。",
                "可以。VS-GC-101 定制珐琅徽章套装支持按您的图稿定制 Logo。",
                "可以印。VS-GC-101 支持按您的图稿定制 Logo，尺寸按图案 25–50 毫米。",
                "可以的。VS-GC-101支持定制，具体价格、起订量和交期需要同事书面确认。",
                "可以的。VS‑GC‑101 的 Logo 可以定制。",
                "可以的，VS-GC-101 的 Logo 可以按您的图稿做成任意造型。",
                "可以的，这款徽章（VS-GC-101）可以按您的 Logo 图稿定制，尺寸 25-50mm。",
                "可以的，这款徽章可以按您的 Logo 定制，尺寸２５–５０毫米。",
                "可以的，VS-GC-101 支持任意造型的 Logo 定制，电镀可选金、银或黑镍。",
                "Yes. VS-GC-101 can be made with your logo in any shape, 25–50 mm per design.",
                "Sure.VS-GC-101 supports custom logos.",
            })
    void zhAnswersAboutThePinSetPassUnchanged(String answer) {
        Result r = check(answer);
        assertThat(r.violations()).as(answer).isEmpty();
        assertThat(r.text()).isEqualTo(answer);
        assertThat(r.refs()).containsExactly("VS-GC-101");
    }

    /** 没有依据的数字照样拦：目录里没有起订量，编号写错的也不是公开编号。 */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "可以的，起订量 100 件。",
                "Yes, VS-GC-101 supports your logo; MOQ is 100 pcs.",
                "可以的。VS-GC-999 的 Logo 可以定制。",
                "可以，VSGC101 支持定制您的 Logo。",
                "可以的。VS-GC-1010 的 Logo 可以定制。",
            })
    void unsupportedNumbersStillBlocked(String answer) {
        assertThat(check(answer).violations()).as(answer).contains(Violation.NUMBER);
    }
}
