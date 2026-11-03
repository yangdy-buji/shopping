package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 运费模板校验文案（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #270）：每条规则的英文与迁移前逐字一致，
 * key 为 {@code FUL_FREIGHT_TEMPLATE_INVALID.<variant>}。
 */
class FreightTemplateValidationMessageTest {

    private static final Money FEE = Money.usd("5.99");

    @Test
    void eachRuleKeepsItsEnglishText() {
        expect(
                template("", "FIXED", List.of(all("STANDARD"))),
                "name is required (at most 64 characters).",
                "nameRequired");
        expect(
                template("T", "NOPE", List.of(all("STANDARD"))),
                "chargeMode must be FIXED, BY_WEIGHT or BY_QUANTITY.",
                "chargeMode");
        expect(template("T", "FIXED", List.of()), "At least one rule is required.", "ruleRequired");
        expect(
                template("T", "FIXED", List.of(rule("NEXT_DAY", "ALL", null, false, BigDecimal.ZERO, FEE, null, null))),
                "serviceLevel must be STANDARD or EXPEDITED.",
                "serviceLevel");
        expect(
                template(
                        "T",
                        "FIXED",
                        List.of(rule("STANDARD", "STATE", List.of("CAL"), false, BigDecimal.ZERO, FEE, null, null))),
                "STATE rules need two-letter state codes.",
                "stateCodes");
        expect(
                template("T", "FIXED", List.of(rule("STANDARD", "ZIP", null, false, BigDecimal.ZERO, FEE, null, null))),
                "regionType must be ALL or STATE.",
                "regionType");
        expect(
                template(
                        "T",
                        "BY_WEIGHT",
                        List.of(rule("STANDARD", "ALL", null, false, BigDecimal.ZERO, FEE, null, null))),
                "firstUnit must be positive.",
                "firstUnitPositive");
        expect(
                template(
                        "T",
                        "FIXED",
                        List.of(rule("STANDARD", "ALL", null, false, BigDecimal.ZERO, Money.usd("-1"), null, null))),
                "Fees and units cannot be negative.",
                "negative");
        expect(
                template(
                        "T",
                        "FIXED",
                        List.of(rule(
                                "STANDARD", "ALL", null, false, BigDecimal.ZERO, Money.usd("100000"), null, null))),
                "Fee is too large.",
                "feeTooLarge");
        expect(
                template(
                        "T",
                        "BY_WEIGHT",
                        List.of(rule("STANDARD", "ALL", null, false, BigDecimal.ONE, FEE, null, Money.usd("1")))),
                "additionalUnit is required when additionalFee is set.",
                "additionalUnitRequired");
        expect(
                template("T", "FIXED", List.of(rule("STANDARD", "ALL", null, true, null, null, null, null))),
                "firstUnit is required.",
                "firstUnitRequired");
        expect(
                template("T", "FIXED", List.of(all("STANDARD"), all("STANDARD"))),
                "Each service level needs exactly one ALL rule.",
                "oneAllRule");
        // usdOnly：Money 目前只接受 USD，无法构造非 USD 金额，该分支是防御性校验
    }

    private static void expect(FreightTemplateDto t, String english, String variant) {
        assertThatThrownBy(() -> SellerFulfillmentService.validate(t, DeliveryBy.PLATFORM))
                .isInstanceOf(BizException.class)
                .hasMessage(english)
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("FUL_FREIGHT_TEMPLATE_INVALID." + variant);
    }

    private static FreightTemplateDto template(String name, String mode, List<FreightRuleDto> rules) {
        return new FreightTemplateDto(null, 1L, name, mode, false, rules, null, null, 1L, DeliveryBy.PLATFORM);
    }

    private static FreightRuleDto all(String level) {
        return rule(level, "ALL", null, false, BigDecimal.ZERO, FEE, null, null);
    }

    private static FreightRuleDto rule(
            String level,
            String regionType,
            List<String> codes,
            boolean undeliverable,
            BigDecimal firstUnit,
            Money firstFee,
            BigDecimal additionalUnit,
            Money additionalFee) {
        return new FreightRuleDto(
                level, regionType, codes, undeliverable, firstUnit, firstFee, additionalUnit, additionalFee, 0);
    }
}
