package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.unit.Units;
import com.yuanyuan.fulfillment.domain.FreightCalculator.ChargeMode;
import com.yuanyuan.fulfillment.domain.FreightCalculator.Item;
import com.yuanyuan.fulfillment.domain.FreightCalculator.Rule;
import com.yuanyuan.fulfillment.domain.FreightCalculator.Template;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 中国站按公斤计费（cn-#74）：重量存磅、模板存盎司，各自取整后整公斤的商品不能多收一档续重。 */
class FreightByGramsTest {

    private static final BigDecimal OZ_PER_LB = new BigDecimal("16");

    /** 首重 1 公斤 8 元、续重每公斤 3 元（后台录公斤，换成盎司两位小数入库）。 */
    private static Template perKilogram(String firstKg, String additionalKg) {
        return new Template(
                1,
                ChargeMode.BY_WEIGHT,
                List.of(new Rule(
                        "STANDARD", "ALL", List.of(), false, oz(firstKg), bd("8"), oz(additionalKg), bd("3"), 1)));
    }

    @ParameterizedTest(name = "{0} 克 × {1} → {2}")
    @CsvSource({
        "1000,1,8.00",
        "1000,2,11.00",
        "1000,5,20.00",
        "1000,100,305.00",
        "500,1,8.00",
        "500,2,8.00",
        "500,3,11.00",
        "2500,2,20.00",
        "1001,1,11.00",
        "999,1,8.00",
        "1,1000,8.00",
        "1,1001,11.00"
    })
    void wholeKilogramsAreNotChargedAnExtraStep(String grams, String quantity, String fee) {
        assertThat(charge(perKilogram("1", "1"), grams, quantity)).isEqualByComparingTo(fee);
    }

    @Test
    void halfKilogramSteps() {
        assertThat(charge(perKilogram("1", "0.5"), "1500", "1")).isEqualByComparingTo("11.00");
        assertThat(charge(perKilogram("1", "0.5"), "1501", "1")).isEqualByComparingTo("14.00");
    }

    /** 美国站仍按盎司算，结果不变。 */
    @Test
    void ouncesModeIsUnchanged() {
        Template t = new Template(
                1,
                ChargeMode.BY_WEIGHT,
                List.of(new Rule("STANDARD", "ALL", List.of(), false, bd("16"), bd("5"), bd("16"), bd("2"), 1)));
        assertThat(FreightCalculator.charge(t, "STANDARD", null, List.of(new Item(bd("1"), bd("16.01"))))
                        .fee())
                .isEqualByComparingTo("7.00");
    }

    private static BigDecimal charge(Template t, String grams, String quantity) {
        BigDecimal weightOz = Units.gramsToPounds(bd(grams)).multiply(OZ_PER_LB);
        return FreightCalculator.chargeByGrams(t, "STANDARD", null, "330106", List.of(new Item(bd(quantity), weightOz)))
                .fee();
    }

    private static BigDecimal oz(String kilograms) {
        return Units.gramsToOunces(bd(kilograms).multiply(bd("1000")));
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }
}
