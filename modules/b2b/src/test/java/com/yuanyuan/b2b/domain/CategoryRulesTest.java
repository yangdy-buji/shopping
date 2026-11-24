package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.api.Bilingual;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 类目“完整”：名称、简介、封面替代文本双语，封面 key 与商品图片同一规则（站点快照契约要求类目有封面）。 */
class CategoryRulesTest {

    static final Bilingual OK = new Bilingual("a", "甲");
    static final String COVER = "product/2026/11/1.webp";

    @Test
    void completeNeedsTextsAndCover() {
        assertThat(CategoryRules.complete(OK, OK, COVER, OK)).isTrue();
        assertThat(CategoryRules.complete(new Bilingual("a", " "), OK, COVER, OK))
                .isFalse();
        assertThat(CategoryRules.complete(OK, null, COVER, OK)).isFalse();
        assertThat(CategoryRules.complete(OK, OK, null, OK)).isFalse();
        assertThat(CategoryRules.complete(OK, OK, "product/1.gif", OK)).isFalse();
        assertThat(CategoryRules.complete(OK, OK, COVER, new Bilingual("", "甲")))
                .isFalse();
        assertThat(CategoryRules.complete(OK, OK, COVER, null)).isFalse();
    }

    /** 类目名称、简介、封面替代文本都会上站：与商品同一份词表、同一匹配规则。 */
    @Test
    void blockedTermsInEveryTextOfBothLanguages() {
        List<String> terms = List.of("supplier", "货源");
        assertThat(CategoryRules.blockedHits(terms, OK, OK, OK)).isEmpty();
        assertThat(CategoryRules.blockedHits(terms, new Bilingual("Our SUPPLIER list", "甲"), OK, OK))
                .containsExactly("supplier");
        assertThat(CategoryRules.blockedHits(terms, OK, new Bilingual("a", "货源稳定"), OK))
                .containsExactly("货源");
        assertThat(CategoryRules.blockedHits(terms, OK, OK, new Bilingual("supplier photo", "甲")))
                .containsExactly("supplier");
        assertThat(CategoryRules.blockedHits(terms, null, null, null)).isEmpty();
        assertThat(CategoryRules.blockedHits(terms, new Bilingual("suppliers", null), OK, OK))
                .as("按词边界，与商品一致")
                .isEmpty();
    }

    @Test
    void mediaKeysOnlyPublicImages() {
        assertThat(MediaKeys.valid("product/2026/11/1.jpg")).isTrue();
        assertThat(MediaKeys.valid("assets/a_b-c.png")).isTrue();
        for (String bad : new String[] {
            null,
            "",
            "aftersale/1.jpg",
            "product/../aftersale/1.jpg",
            "product/1.gif",
            "product/1.JPG",
            "https://x.test/product/1.jpg",
            "/product/1.jpg",
            "product/a b.jpg",
            "product/" + "a".repeat(250) + ".jpg"
        }) {
            assertThat(MediaKeys.valid(bad)).as(String.valueOf(bad)).isFalse();
        }
    }
}
