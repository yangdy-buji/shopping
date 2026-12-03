package com.yuanyuan.common.unit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 公制 ↔ 英制换算，一处实现（中国站设计 §5.5 第 5 条，变更 cn-#6、cn-#24）：库里保持英制列（重量 oz 两位小数 / lb 三位小数，尺寸 in 两位小数），
 * 中国站只在边界换算（后台录入与展示用克 / 厘米，快递鸟接入包里转换）。
 *
 * <p>精度：录入整数克 → oz（两位）或 lb（三位）→ 再换回整数克，结果不变（两位 oz 的最大误差 0.14 克、三位 lb 0.23 克，都小于半克）；
 * 录入一位小数的厘米 → in（两位）→ 再换回一位小数的厘米，结果不变（最大误差 0.13 毫米）。舍入一律 HALF_UP。空值原样返回。
 */
public final class Units {

    /** 1 盎司（常衡）= 28.349523125 克（国际定义，精确值）。 */
    public static final BigDecimal GRAMS_PER_OUNCE = new BigDecimal("28.349523125");

    /** 1 磅 = 453.59237 克（国际定义，精确值）。 */
    public static final BigDecimal GRAMS_PER_POUND = new BigDecimal("453.59237");

    /** 1 英寸 = 2.54 厘米（精确值）。 */
    public static final BigDecimal CENTIMETERS_PER_INCH = new BigDecimal("2.54");

    private static final int DIVISION_SCALE = 10;

    private Units() {}

    /** 克 → 盎司，两位小数（与 weight_oz 列一致）。 */
    public static BigDecimal gramsToOunces(BigDecimal grams) {
        return grams == null
                ? null
                : grams.divide(GRAMS_PER_OUNCE, DIVISION_SCALE, RoundingMode.HALF_UP)
                        .setScale(2, RoundingMode.HALF_UP);
    }

    /** 盎司 → 克，整数。 */
    public static BigDecimal ouncesToGrams(BigDecimal ounces) {
        return ounces == null ? null : ounces.multiply(GRAMS_PER_OUNCE).setScale(0, RoundingMode.HALF_UP);
    }

    /** 克 → 磅，三位小数（与 weight_lb 列一致）。 */
    public static BigDecimal gramsToPounds(BigDecimal grams) {
        return grams == null
                ? null
                : grams.divide(GRAMS_PER_POUND, DIVISION_SCALE, RoundingMode.HALF_UP)
                        .setScale(3, RoundingMode.HALF_UP);
    }

    /** 磅 → 克，整数。 */
    public static BigDecimal poundsToGrams(BigDecimal pounds) {
        return pounds == null ? null : pounds.multiply(GRAMS_PER_POUND).setScale(0, RoundingMode.HALF_UP);
    }

    /** 厘米 → 英寸，两位小数（与 length_in / width_in / height_in 列一致）。 */
    public static BigDecimal centimetersToInches(BigDecimal centimeters) {
        return centimeters == null
                ? null
                : centimeters
                        .divide(CENTIMETERS_PER_INCH, DIVISION_SCALE, RoundingMode.HALF_UP)
                        .setScale(2, RoundingMode.HALF_UP);
    }

    /** 英寸 → 厘米，一位小数（毫米）。 */
    public static BigDecimal inchesToCentimeters(BigDecimal inches) {
        return inches == null ? null : inches.multiply(CENTIMETERS_PER_INCH).setScale(1, RoundingMode.HALF_UP);
    }
}
