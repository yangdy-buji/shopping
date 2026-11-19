package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.ComplianceRulesApi.RuleSetContent;
import com.yuanyuan.product.api.ComplianceRulesApi.WordRule;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 合规规则库新增类别 CONTENT_REDLINE（平台 SPI 计划 G1）：可以发布；发品校验的各判定与巡检（scan）不读这一类；按类别带位置扫描供 agent 内容红线检查用。
 */
class RuleBookContentRedlineTest {

    private static RuleBook withRedline() {
        List<WordRule> rules = new ArrayList<>(ContentRules.builtinContent().rules());
        rules.add(new WordRule("redline.origin.usa", RuleBook.CONTENT_REDLINE, "REGEX", "made in usa"));
        return RuleBook.of(
                new RuleSetContent(rules, ContentRules.builtinContent().capsAllowed(), List.of(), List.of()));
    }

    @Test
    void redlineRulesDoNotChangeListingChecksOrInspection() {
        RuleBook plain = RuleBook.of(ContentRules.builtinContent());
        RuleBook book = withRedline();
        String text = "Made in USA, the best lamp. Relieves arthritis pain. Now $19.99";
        assertThat(book.prohibited(text)).isEqualTo(plain.prohibited(text));
        assertThat(book.healthClaim(text)).isEqualTo(plain.healthClaim(text));
        assertThat(book.priceOrPromo(text)).isEqualTo(plain.priceOrPromo(text));
        assertThat(book.scan(text)).isEqualTo(plain.scan(text));
        assertThat(book.defines(RuleBook.CONTENT_REDLINE)).isTrue();
        assertThat(plain.defines(RuleBook.CONTENT_REDLINE)).isFalse();
    }

    @Test
    void scanSpansReturnsPositionsForTheRequestedKinds() {
        RuleBook book = withRedline();
        String text = "Made in USA. The best lamp; relieves arthritis pain";
        List<RuleBook.SpanHit> hits =
                book.scanSpans(text, Set.of(RuleBook.CONTENT_REDLINE, RuleBook.PROHIBITED, RuleBook.HEALTH_VERB));
        assertThat(hits)
                .extracting(RuleBook.SpanHit::kind)
                .containsExactlyInAnyOrder(RuleBook.CONTENT_REDLINE, RuleBook.PROHIBITED, RuleBook.HEALTH_VERB);
        for (RuleBook.SpanHit h : hits) {
            if (!RuleBook.HEALTH_VERB.equals(h.kind())) {
                assertThat(text.substring(h.start(), h.end())).isEqualTo(h.matched());
            }
        }
        RuleBook.SpanHit verb = hits.stream()
                .filter(h -> RuleBook.HEALTH_VERB.equals(h.kind()))
                .findFirst()
                .orElseThrow();
        assertThat(text.substring(verb.start(), verb.end())).isEqualTo("relieves");
        assertThat(verb.matched()).isEqualTo("relieves … arthritis");
        // 只扫描指定类别；DISEASE 单独不记
        assertThat(book.scanSpans(text, Set.of(RuleBook.PRICE))).isEmpty();
        assertThat(book.scanSpans("arthritis", Set.of(RuleBook.HEALTH_VERB, RuleBook.DISEASE)))
                .isEmpty();
        assertThat(book.scanSpans(null, Set.of(RuleBook.PROHIBITED))).isEmpty();
    }
}
