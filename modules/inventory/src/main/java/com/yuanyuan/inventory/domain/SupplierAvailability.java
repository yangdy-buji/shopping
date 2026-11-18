package com.yuanyuan.inventory.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 供应商虚拟仓的可售数（供应链 S1；供应链页“库存”行：可售 = min(供应商实库 − 安全水位, 上限)，平台本地预占）。纯计算。
 *
 * <p>安全水位 S：库存行 safety_stock 大于 0 时取它，否则取默认值 max(下限, ⌈报告数 × 比例⌉)（sys_config
 * inventory.supplier.safety-default / safety-ratio，默认 5 件与 10%）。目标可售 target = min(报告数 − S, 上限)；
 * 新 available = max(0, target + 行上 safety_stock − 已预占 − 已扣减未出库)。
 *
 * <p>行上 safety_stock 为 0（默认水位）时即 max(0, target − locked − committed)；行上设了安全库存时，现有口径“可分配 = 可售 − 安全库存”
 * 会再扣一次，所以 available 里把它加回，避免重复扣减（可分配量仍是 target − locked − committed）。
 */
public final class SupplierAvailability {

    private SupplierAvailability() {}

    /** 默认安全水位：max(minimum, ⌈reported × ratio⌉)。 */
    public static BigDecimal defaultSafety(BigDecimal reported, BigDecimal minimum, BigDecimal ratio) {
        BigDecimal byRatio = reported.multiply(ratio).setScale(0, RoundingMode.CEILING);
        return byRatio.max(minimum);
    }

    /**
     * @param reported 供应商报告的可用数（≥ 0）
     * @param cap 上限，为空表示不设上限
     * @param rowSafety 库存行上的 safety_stock
     * @param defaultSafety 行上为 0 时采用的默认安全水位
     * @return 同步后的 available
     */
    public static BigDecimal available(
            BigDecimal reported,
            BigDecimal cap,
            BigDecimal rowSafety,
            BigDecimal defaultSafety,
            BigDecimal locked,
            BigDecimal committed) {
        BigDecimal safety = rowSafety.signum() > 0 ? rowSafety : defaultSafety;
        BigDecimal target = reported.subtract(safety);
        if (cap != null) {
            target = target.min(cap);
        }
        return target.add(rowSafety).subtract(locked).subtract(committed).max(BigDecimal.ZERO);
    }
}
