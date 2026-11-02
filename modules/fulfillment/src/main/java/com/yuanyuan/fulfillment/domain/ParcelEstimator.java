package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.fulfillment.api.LabelFailReason;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 包裹估算（履约“批量打单”）：产品重量（weight_lb × 16 换算盎司）× 数量合计，加推荐箱规皮重；箱规取能装下该重量的体积最小者。
 * 人工打单可指定箱规与实际称重（覆盖估算）。任一行缺重量 → MISSING_WEIGHT；没有能装下的箱规 → NO_PACKAGING。
 */
public final class ParcelEstimator {

    static final BigDecimal OZ_PER_LB = BigDecimal.valueOf(16);

    private ParcelEstimator() {}

    public record Line(long itemId, BigDecimal quantity, BigDecimal weightLb) {}

    public record Preset(
            String code,
            BigDecimal lengthIn,
            BigDecimal widthIn,
            BigDecimal heightIn,
            BigDecimal tareWeightOz,
            BigDecimal maxWeightOz,
            boolean enabled) {
        BigDecimal volume() {
            return lengthIn.multiply(widthIn).multiply(heightIn);
        }
    }

    public record Parcel(
            BigDecimal weightOz, BigDecimal lengthIn, BigDecimal widthIn, BigDecimal heightIn, String packagingCode) {}

    /** failure 非空表示不能估算。 */
    public record Result(Parcel parcel, LabelFailReason failure) {
        public boolean ok() {
            return failure == null;
        }
    }

    public static Result estimate(
            List<Line> lines, List<Preset> presets, String packagingOverride, BigDecimal weightOverrideOz) {
        BigDecimal items = BigDecimal.ZERO;
        for (Line l : lines) {
            if (l.weightLb() == null || l.weightLb().signum() <= 0) {
                if (weightOverrideOz == null) {
                    return new Result(null, LabelFailReason.MISSING_WEIGHT);
                }
                continue;
            }
            items = items.add(l.weightLb().multiply(OZ_PER_LB).multiply(l.quantity()));
        }
        Optional<Preset> preset;
        if (packagingOverride != null && !packagingOverride.isBlank()) {
            preset = presets.stream()
                    .filter(p -> p.code().equals(packagingOverride))
                    .findFirst();
        } else {
            BigDecimal need = items;
            preset = presets.stream()
                    .filter(Preset::enabled)
                    .filter(p -> p.maxWeightOz() == null
                            || need.add(p.tareWeightOz()).compareTo(p.maxWeightOz()) <= 0)
                    .min(Comparator.comparing(Preset::volume));
        }
        if (preset.isEmpty()) {
            return new Result(null, LabelFailReason.NO_PACKAGING);
        }
        Preset p = preset.get();
        BigDecimal weight = weightOverrideOz != null
                ? weightOverrideOz
                : items.add(p.tareWeightOz());
        weight = weight.setScale(1, RoundingMode.CEILING);
        if (weight.signum() <= 0) {
            return new Result(null, LabelFailReason.MISSING_WEIGHT);
        }
        return new Result(new Parcel(weight, p.lengthIn(), p.widthIn(), p.heightIn(), p.code()), null);
    }
}
