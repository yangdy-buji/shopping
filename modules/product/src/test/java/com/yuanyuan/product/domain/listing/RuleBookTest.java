package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.ComplianceRulesApi.CategoryWarning;
import com.yuanyuan.product.api.ComplianceRulesApi.InspectionHit;
import com.yuanyuan.product.api.ComplianceRulesApi.RuleSetContent;
import com.yuanyuan.product.api.ComplianceRulesApi.ShipDefault;
import com.yuanyuan.product.api.ComplianceRulesApi.WordRule;
import com.yuanyuan.product.api.ShipRestriction;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RuleBookTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    /** 规则库读到的内容（JSON 往返）与内置规则判定逐条一致：外置不改变校验结果。 */
    @Test
    void loadedRulesBehaveExactlyLikeBuiltin() {
        RuleSetContent loaded =
                JSON.readValue(JSON.writeValueAsString(ContentRules.builtinContent()), RuleSetContent.class);
        assertThat(loaded).isEqualTo(ContentRules.builtinContent());
        RuleBook book = RuleBook.of(loaded);
        List<String> corpus = List.of(
                "Now $19.99 only, 20% off",
                "Costs $1,299.00 or $5 and less than 2 cents per use",
                "100% guaranteed, the best-selling #1 miracle",
                "For best results use before bed, best suited for adults",
                "Clinically proven formula. Relieves arthritis pain. Kills 99.9% of germs",
                "Treats the flu; heals nothing else",
                "AMAZING USB-C HDMI Cable from ASUS",
                "Wholesale-grade steel with 100% cotton cover, 2.4 GHz",
                "Number one, top-rated, replica, knock-off, greatest, finest, risk-free");
        for (String text : corpus) {
            assertThat(book.prohibited(text)).isEqualTo(ContentRules.prohibited(text));
            assertThat(book.priceOrPromo(text)).isEqualTo(ContentRules.priceOrPromo(text));
            assertThat(book.healthClaim(text)).isEqualTo(ContentRules.healthClaim(text));
            assertThat(book.allCaps(text, "ASUS")).isEqualTo(ContentRules.allCaps(text, "ASUS"));
        }
    }

    @Test
    void builtinKeepsTheHistoricBehaviour() {
        assertThat(ContentRules.prohibited("For best results")).isEmpty();
        assertThat(ContentRules.prohibited("the best cable")).isNotEmpty();
        assertThat(ContentRules.healthClaim("Relieves arthritis pain")).hasSize(1);
        assertThat(ContentRules.allCaps("AMAZING USB-C", null)).hasSize(1);
        // 全大写判定大小写敏感：不能被规则的不区分大小写影响
        assertThat(ContentRules.allCaps("Amazing cable", null)).isEmpty();
    }

    @Test
    void addedWordRuleTakesEffectAndIsScanned() {
        List<WordRule> rules = new ArrayList<>(ContentRules.builtinContent().rules());
        rules.add(new WordRule("ops.snake-oil", RuleBook.PROHIBITED, "WORD", "snake oil"));
        RuleBook book = RuleBook.of(new RuleSetContent(rules, List.of(), List.of(), List.of()));
        assertThat(book.prohibited("Real SNAKE OIL here")).hasSize(1);
        assertThat(book.prohibited("snake oils")).isEmpty();
        assertThat(book.scan("Real snake oil"))
                .extracting(RuleBook.RuleHit::ruleCode)
                .contains("ops.snake-oil");
        assertThat(book.scan("Relieves arthritis pain"))
                .extracting(RuleBook.RuleHit::kind)
                .contains(RuleBook.HEALTH_VERB);
        assertThat(book.scan(null)).isEmpty();
    }

    @Test
    void invalidContentRejected() {
        assertThatThrownBy(() -> RuleBook.of(null)).isInstanceOf(RuleBook.InvalidRules.class);
        assertThatThrownBy(() -> RuleBook.of(content(new WordRule("a", "NOPE", "REGEX", "x"))))
                .isInstanceOf(RuleBook.InvalidRules.class);
        assertThatThrownBy(() -> RuleBook.of(content(new WordRule("a", RuleBook.PRICE, "REGEX", "(unclosed"))))
                .isInstanceOf(RuleBook.InvalidRules.class);
        assertThatThrownBy(() -> RuleBook.of(content(new WordRule("a", RuleBook.PRICE, "REGEX", "x*"))))
                .isInstanceOfSatisfying(
                        RuleBook.InvalidRules.class,
                        e -> assertThat(e.variant()).isEqualTo("patternMatchesEmpty"));
        assertThatThrownBy(() -> RuleBook.of(content(
                        new WordRule("a", RuleBook.PRICE, "REGEX", "x"),
                        new WordRule("a", RuleBook.PRICE, "REGEX", "y"))))
                .isInstanceOf(RuleBook.InvalidRules.class);
        assertThatThrownBy(() -> RuleBook.of(new RuleSetContent(
                        List.of(new WordRule("a", RuleBook.PRICE, "REGEX", "x")),
                        null,
                        List.of(new CategoryWarning(1, Set.of("NOPE"))),
                        null)))
                .isInstanceOf(RuleBook.InvalidRules.class);
    }

    private static RuleSetContent content(WordRule... rules) {
        return new RuleSetContent(List.of(rules), null, null, null);
    }

    @Test
    void categoryWarningsAndShipDefaultsFollowThePath() {
        ShipRestriction shallow = new ShipRestriction(Set.of(), true, false, null);
        ShipRestriction deep = new ShipRestriction(Set.of(), false, false, null);
        RuleBook book = RuleBook.of(new RuleSetContent(
                List.of(new WordRule("a", RuleBook.PRICE, "REGEX", "x")),
                null,
                List.of(new CategoryWarning(1, Set.of("PROP65")), new CategoryWarning(9, Set.of("HAZMAT"))),
                List.of(new ShipDefault(1, shallow), new ShipDefault(5, deep))));
        assertThat(book.requiredFlags("/1/5/")).containsExactly("PROP65");
        assertThat(book.requiredFlags(null)).isEmpty();
        assertThat(book.shipDefault("/1/5/")).contains(deep);
        assertThat(book.shipDefault("/1/")).contains(shallow);
        assertThat(book.shipDefault("/7/")).isEmpty();
    }

    @Test
    void inspectionReportsWordsAndMissingWarnings() {
        List<ComplianceInspection.Field> fields = List.of(
                new ComplianceInspection.Field("Title", "The best cable"),
                new ComplianceInspection.Field("Description", "Nice"));
        List<InspectionHit> hits =
                ComplianceInspection.inspect(ContentRules.BUILTIN, fields, Set.of("PROP65", "NET_CONTENT"), null);
        assertThat(hits).extracting(InspectionHit::kind).containsExactly(RuleBook.PROHIBITED, "MISSING_WARNING");
        assertThat(ComplianceInspection.inspect(
                        ContentRules.BUILTIN,
                        List.of(new ComplianceInspection.Field("Title", "Plain cable")),
                        Set.of("PROP65"),
                        new Compliance(new Compliance.Prop65(false, null, null), null, null, null, null, null)))
                .isEmpty();
        // 指纹与顺序无关
        List<InspectionHit> reversed = new ArrayList<>(hits);
        java.util.Collections.reverse(reversed);
        assertThat(ComplianceInspection.hash(reversed)).isEqualTo(ComplianceInspection.hash(hits));
    }
}
