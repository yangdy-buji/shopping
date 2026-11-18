package com.yuanyuan.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 供应商虚拟仓可售数公式（供应链 S1）：目标可售 = min(报告数 − 安全水位, 上限)，再扣本地预占与已扣减未出库。 */
class SupplierAvailabilityTest {

    @ParameterizedTest(name = "reported={0} ratio→ {2}")
    @CsvSource({
        // reported, minimum, expected default safety（比例 10%，向上取整）
        "0, 5, 5",
        "10, 5, 5",
        "50, 5, 5",
        "51, 5, 6",
        "200, 5, 20",
    })
    void defaultSafetyIsTheLargerOfMinimumAndRatio(String reported, String minimum, String expected) {
        assertThat(SupplierAvailability.defaultSafety(dec(reported), dec(minimum), new BigDecimal("0.10")))
                .isEqualByComparingTo(expected);
    }

    @ParameterizedTest(name = "reported={0} cap={1} rowSafety={2} default={3} locked={4} committed={5} → {6}")
    @CsvSource(
            nullValues = "-",
            value = {
                // 卡内例子：报告 10、默认安全水位 5、已锁 2 → 3
                "10, -, 0, 5, 2, 0, 3",
                // 无预占
                "20, -, 0, 5, 0, 0, 15",
                // 上限生效
                "100, 30, 0, 10, 0, 0, 30",
                "100, 30, 0, 10, 4, 1, 25",
                // 报告低于安全水位 → 0（不为负）
                "3, -, 0, 5, 0, 0, 0",
                "0, -, 0, 5, 0, 0, 0",
                // 预占超过目标（供应商可用数下降）→ 0
                "8, -, 0, 5, 6, 0, 0",
                // 行上设了安全库存：available 含该安全库存，可分配（available − 行安全库存）仍是 target − 预占
                "10, -, 5, 99, 2, 0, 8",
                "10, 4, 5, 99, 2, 0, 7",
                // 行上安全库存但供应商已无货：不凭空出现可售
                "0, -, 5, 99, 0, 0, 0",
                "3, -, 5, 99, 0, 0, 3",
            })
    void availableAfterSync(
            String reported,
            String cap,
            String rowSafety,
            String defaultSafety,
            String locked,
            String committed,
            String expected) {
        BigDecimal available = SupplierAvailability.available(
                dec(reported),
                cap == null ? null : dec(cap),
                dec(rowSafety),
                dec(defaultSafety),
                dec(locked),
                dec(committed));
        assertThat(available).isEqualByComparingTo(expected);
        // 可分配量（现有口径：可售 − 行上安全库存）不超过 min(报告数 − 安全水位, 上限) − 预占 − 已扣减
        BigDecimal safety = dec(rowSafety).signum() > 0 ? dec(rowSafety) : dec(defaultSafety);
        BigDecimal target = dec(reported).subtract(safety);
        if (cap != null) {
            target = target.min(dec(cap));
        }
        BigDecimal allocatable = available.subtract(dec(rowSafety)).max(BigDecimal.ZERO);
        assertThat(allocatable)
                .isEqualByComparingTo(
                        target.subtract(dec(locked)).subtract(dec(committed)).max(BigDecimal.ZERO));
    }

    private static BigDecimal dec(String s) {
        return new BigDecimal(s);
    }
}
