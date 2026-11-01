package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingDocument.AttrValue;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Specifications 行与属性的对应规则（名称规范化、数值 + 单位比较）。 */
class SpecificationMatchingTest {

    static final Attribute CAPACITY_OZ =
            new Attribute("capacity_oz", "Capacity", "NORMAL", "NUMBER", "oz", true, List.of());
    static final Attribute CAPACITY_CUPS =
            new Attribute("capacity_cups", "Capacity (cups)", "NORMAL", "NUMBER", "cups", true, List.of());
    static final Attribute BATTERY =
            new Attribute("battery_life_hours", "Battery life", "NORMAL", "NUMBER", "hours", false, List.of());
    static final Attribute WATTAGE = new Attribute("wattage", "Wattage", "NORMAL", "NUMBER", "W", false, List.of());
    static final Attribute FAN_TYPE =
            new Attribute("fan_type", "Fan type", "NORMAL", "SINGLE", null, true, List.of("Tower", "Desk"));

    @Test
    void capacityMatchesBothCapacityAttributesTheSameWay() {
        assertThat(SpecificationMatching.match("Capacity", List.of(CAPACITY_OZ, WATTAGE)))
                .contains(CAPACITY_OZ);
        assertThat(SpecificationMatching.match("Capacity", List.of(CAPACITY_CUPS, WATTAGE)))
                .contains(CAPACITY_CUPS);
        assertThat(SpecificationMatching.match("capacity_cups", List.of(CAPACITY_CUPS)))
                .contains(CAPACITY_CUPS);
        assertThat(SpecificationMatching.match("Capacity (cups)", List.of(CAPACITY_CUPS)))
                .contains(CAPACITY_CUPS);
        assertThat(SpecificationMatching.match("Battery Life", List.of(BATTERY)))
                .contains(BATTERY);
        assertThat(SpecificationMatching.match("Battery life (hours)", List.of(BATTERY)))
                .contains(BATTERY);
        assertThat(SpecificationMatching.match("Fan-Type", List.of(FAN_TYPE))).contains(FAN_TYPE);
        assertThat(SpecificationMatching.match("Jar capacity", List.of(CAPACITY_OZ)))
                .isEmpty();
        // 一行对应多个属性时不对应
        assertThat(SpecificationMatching.match("Capacity", List.of(CAPACITY_OZ, CAPACITY_CUPS)))
                .isEmpty();
    }

    @Test
    void numbersCompareNumberAndEquivalentUnit() {
        AttrValue forty = new AttrValue(List.of("40"), new BigDecimal("40"), null);
        assertThat(SpecificationMatching.agrees(CAPACITY_OZ, forty, "40 fl oz")).isTrue();
        assertThat(SpecificationMatching.agrees(CAPACITY_OZ, forty, "40 oz. (pitcher)"))
                .isTrue();
        assertThat(SpecificationMatching.agrees(CAPACITY_OZ, forty, "40")).isTrue();
        assertThat(SpecificationMatching.agrees(CAPACITY_OZ, forty, "48 fl oz")).isFalse();
        assertThat(SpecificationMatching.agrees(CAPACITY_OZ, forty, "40 cups")).isFalse();
        assertThat(SpecificationMatching.agrees(CAPACITY_OZ, forty, "large")).isFalse();
        AttrValue thirty = new AttrValue(List.of("30 hours"), new BigDecimal("30"), "hours");
        assertThat(SpecificationMatching.agrees(BATTERY, thirty, "Up to 30 hours"))
                .isTrue();
        assertThat(SpecificationMatching.agrees(BATTERY, thirty, "approx. 30 hrs"))
                .isTrue();
        assertThat(SpecificationMatching.agrees(
                        WATTAGE, new AttrValue(List.of("1200"), new BigDecimal("1200"), null), "1200 watts"))
                .isTrue();
        assertThat(SpecificationMatching.agrees(FAN_TYPE, AttrValue.text("Tower"), " tower "))
                .isTrue();
        assertThat(SpecificationMatching.display(thirty, BATTERY)).isEqualTo("30 hours");
        assertThat(SpecificationMatching.display(forty, CAPACITY_OZ)).isEqualTo("40 oz");
    }

    @Test
    void rowValuesConvertWithTheSameRules() {
        assertThat(SpecificationMatching.toValue(CAPACITY_OZ, "40 fl oz"))
                .hasValueSatisfying(v -> assertThat(v.number()).isEqualByComparingTo("40"));
        assertThat(SpecificationMatching.toValue(CAPACITY_OZ, "1.2 L")).isEmpty(); // 不换算
        assertThat(SpecificationMatching.toValue(FAN_TYPE, "desk"))
                .hasValueSatisfying(v -> assertThat(v.values()).containsExactly("Desk"));
        assertThat(SpecificationMatching.toValue(FAN_TYPE, "Box")).isEmpty();
        Attribute multi = new Attribute(
                "connectivity", "Connectivity", "NORMAL", "MULTI", null, true, List.of("Bluetooth", "USB-C"));
        assertThat(SpecificationMatching.toValue(multi, "Bluetooth / usb-c"))
                .hasValueSatisfying(v -> assertThat(v.values()).containsExactly("Bluetooth", "USB-C"));
        assertThat(SpecificationMatching.toValue(multi, "Bluetooth, Wi-Fi")).isEmpty();
        Attribute text = new Attribute("cable", "Cable", "NORMAL", "TEXT", null, false, List.of());
        assertThat(SpecificationMatching.toValue(text, " ")).isEmpty();
    }
}
