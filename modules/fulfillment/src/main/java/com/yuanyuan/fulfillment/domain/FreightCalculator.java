package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.unit.Units;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UndeliverableReason;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 运费模板计费（履约与物流“运费模板只算基础运费”；满额包邮与运费券在营销）。规则匹配：同一服务级别下按 priority 升序，
 * 先找包含收货州的 STATE 规则，再用 ALL 兜底；命中 undeliverable 规则即不配送。中国站（C3-3c，cn-#35）：PROVINCE 规则的
 * regionCodes 为省级区划代码前两位（如 "54" 西藏、"65" 新疆），按收货地址 6 位区划代码的前两位匹配，先于 STATE 与 ALL；
 * 偏远省份加价或不配送都用 PROVINCE 规则表达。计费：
 * FIXED 取首费；BY_WEIGHT / BY_QUANTITY 按总重量（oz）或总件数，首重 / 首件内收首费，超出部分按续重单位向上取整收续费。
 */
public final class FreightCalculator {

    private FreightCalculator() {}

    public enum ChargeMode {
        FIXED,
        BY_WEIGHT,
        BY_QUANTITY
    }

    public record Rule(
            String serviceLevel,
            String regionType,
            List<String> regionCodes,
            boolean undeliverable,
            BigDecimal firstUnit,
            BigDecimal firstFee,
            BigDecimal additionalUnit,
            BigDecimal additionalFee,
            int priority) {}

    public record Template(long id, ChargeMode mode, List<Rule> rules) {}

    /** @param weightOz 单件重量（oz），未知为空（按 0） */
    public record Item(BigDecimal quantity, BigDecimal weightOz) {}

    /**
     * @param reason 不可配送原因码（可配送为 null）
     * @param reasonText 不可配送时面向买家的文案 key 与参数（{@link UndeliverableReason#text}，提示文案 I18N 第二阶段 Y 组）
     */
    public record Result(boolean deliverable, BigDecimal fee, UndeliverableReason reason, MessageText reasonText) {
        static Result undeliverable(UndeliverableReason reason, MessageText text) {
            return new Result(false, BigDecimal.ZERO, reason, text);
        }
    }

    public static Result charge(Template t, String serviceLevel, String state, List<Item> items) {
        return charge(t, serviceLevel, state, null, items);
    }

    /**
     * 中国站按克计费（cn-#74）：商品重量存磅（三位小数）、模板首重续重存盎司（两位小数），各自取整后 1 公斤分别是 35.28 oz 与 35.27 oz，
     * 直接比较会多收一档续重。两边先还原成整数克（{@link Units} 保证录入的整数克能还原）再计费；其他计费方式与 {@link #charge} 相同。
     */
    public static Result chargeByGrams(
            Template t, String serviceLevel, String state, String regionCode, List<Item> items) {
        if (t.mode() != ChargeMode.BY_WEIGHT) {
            return charge(t, serviceLevel, state, regionCode, items);
        }
        List<Rule> rules = t.rules().stream()
                .map(r -> new Rule(
                        r.serviceLevel(),
                        r.regionType(),
                        r.regionCodes(),
                        r.undeliverable(),
                        Units.ouncesToGrams(r.firstUnit()),
                        r.firstFee(),
                        stepGrams(r.additionalUnit()),
                        r.additionalFee(),
                        r.priority()))
                .toList();
        List<Item> grams = items.stream()
                .map(i -> new Item(i.quantity(), Units.ouncesToGrams(i.weightOz())))
                .toList();
        return charge(new Template(t.id(), t.mode(), rules), serviceLevel, state, regionCode, grams);
    }

    /** 续重单位大于 0 时至少 1 克：取整成 0 会变成不收续费。 */
    private static BigDecimal stepGrams(BigDecimal ounces) {
        return ounces.signum() > 0 ? Units.ouncesToGrams(ounces).max(BigDecimal.ONE) : ounces;
    }

    /** @param regionCode 中国站收货地址 6 位行政区划代码（按前两位匹配 PROVINCE 规则），美国站为空 */
    public static Result charge(Template t, String serviceLevel, String state, String regionCode, List<Item> items) {
        Rule rule = match(t, serviceLevel, state, regionCode);
        if (rule == null) {
            return Result.undeliverable(
                    UndeliverableReason.SERVICE_LEVEL_UNAVAILABLE,
                    UndeliverableReason.SERVICE_LEVEL_UNAVAILABLE.text(serviceLevel.toLowerCase(Locale.ROOT)));
        }
        if (rule.undeliverable()) {
            return Result.undeliverable(
                    UndeliverableReason.REGION_RESTRICTED, UndeliverableReason.REGION_RESTRICTED.text(state));
        }
        BigDecimal units = switch (t.mode()) {
            case FIXED -> BigDecimal.ZERO;
            case BY_WEIGHT ->
                items.stream()
                        .map(i -> (i.weightOz() == null ? BigDecimal.ZERO : i.weightOz()).multiply(i.quantity()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
            case BY_QUANTITY -> items.stream().map(Item::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        };
        BigDecimal fee = rule.firstFee();
        if (t.mode() != ChargeMode.FIXED
                && units.compareTo(rule.firstUnit()) > 0
                && rule.additionalUnit().signum() > 0) {
            BigDecimal steps = units.subtract(rule.firstUnit()).divide(rule.additionalUnit(), 0, RoundingMode.CEILING);
            fee = fee.add(rule.additionalFee().multiply(steps));
        }
        return new Result(true, fee.setScale(2, RoundingMode.HALF_UP), null, null);
    }

    /** 同一服务级别：STATE 规则（包含收货州）优先于 ALL，各自按 priority 升序取第一条。 */
    static Rule match(Template t, String serviceLevel, String state) {
        return match(t, serviceLevel, state, null);
    }

    /** 同一服务级别：PROVINCE（包含区划代码前两位）先于 STATE（包含收货州）先于 ALL，各自按 priority 升序取第一条。 */
    static Rule match(Template t, String serviceLevel, String state, String regionCode) {
        List<Rule> sameLevel = t.rules().stream()
                .filter(r -> r.serviceLevel().equals(serviceLevel))
                .sorted(Comparator.comparingInt(Rule::priority))
                .toList();
        String province = provinceOf(regionCode);
        if (province != null) {
            for (Rule r : sameLevel) {
                if ("PROVINCE".equals(r.regionType())
                        && r.regionCodes() != null
                        && r.regionCodes().contains(province)) {
                    return r;
                }
            }
        }
        if (state != null) {
            for (Rule r : sameLevel) {
                if ("STATE".equals(r.regionType())
                        && r.regionCodes() != null
                        && r.regionCodes().contains(state)) {
                    return r;
                }
            }
        }
        return sameLevel.stream()
                .filter(r -> "ALL".equals(r.regionType()))
                .findFirst()
                .orElse(null);
    }

    /** 6 位行政区划代码的省级前两位；不是 6 位数字返回 null。 */
    static String provinceOf(String regionCode) {
        return regionCode != null && regionCode.matches("\\d{6}") ? regionCode.substring(0, 2) : null;
    }
}
