package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UndeliverableReason;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 运费模板计费（履约与物流“运费模板只算基础运费”；满额包邮与运费券在营销）。规则匹配：同一服务级别下按 priority 升序，
 * 先找包含收货州的 STATE 规则，再用 ALL 兜底；命中 undeliverable 规则即不配送。计费：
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
        Rule rule = match(t, serviceLevel, state);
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
        List<Rule> sameLevel = t.rules().stream()
                .filter(r -> r.serviceLevel().equals(serviceLevel))
                .sorted(Comparator.comparingInt(Rule::priority))
                .toList();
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
}
