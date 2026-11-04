package com.yuanyuan.inventory.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 移动加权成本（库存与仓储 offer_cost；切片 D2，变更 iteration-4 #403、#406）。纯函数：
 *
 * <ul>
 *   <li>有旧均价：avg = (在手 × 旧均价 + 收货数量 × 单价) ÷ (在手 + 收货数量)，4 位小数四舍五入；在手 + 收货为 0 时不变
 *   <li>没有旧均价（第一次取得单价）：均价 = 单价；此前已在库的数量（经调整 / 盘点进来、没有成本）一并按该单价计价，
 *       返回 adoptedQuantity = 在手数量，供账本补记（COST_ADOPTION），否则账面价值会比“在库数量 × 均价”少这一块
 * </ul>
 *
 * 在手数量取全仓 available + locked + committed（残次按零账面，不计入）。
 */
public final class MovingAverageCost {

    private MovingAverageCost() {}

    /**
     * @param newAverage 收货后的均价（4 位小数）
     * @param adoptedQuantity 第一次定价时被一并计价的已在库数量；有旧均价时为 0
     */
    public record Receipt(BigDecimal newAverage, BigDecimal adoptedQuantity) {}

    /**
     * @param onHand 收货前的全仓在手数量
     * @param oldAverage 旧均价，没有成本记录为 null
     * @param quantity 收货数量（≥ 0）
     * @param unitCost 收货单价（≥ 0）
     */
    public static Receipt receive(BigDecimal onHand, BigDecimal oldAverage, BigDecimal quantity, BigDecimal unitCost) {
        BigDecimal held = onHand == null || onHand.signum() < 0 ? BigDecimal.ZERO : onHand;
        if (oldAverage == null) {
            return new Receipt(unitCost.setScale(4, RoundingMode.HALF_UP), held);
        }
        BigDecimal total = held.add(quantity);
        if (total.signum() == 0) {
            return new Receipt(oldAverage, BigDecimal.ZERO);
        }
        BigDecimal avg =
                held.multiply(oldAverage).add(quantity.multiply(unitCost)).divide(total, 4, RoundingMode.HALF_UP);
        return new Receipt(avg, BigDecimal.ZERO);
    }
}
