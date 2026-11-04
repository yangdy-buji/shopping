package com.yuanyuan.inventory.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.inventory.api.InventoryError;
import java.math.BigDecimal;

/**
 * 调整单类型与它对库存的影响（stock_adjustment.type）。
 *
 * <ul>
 *   <li>INBOUND 采购入库：数量为正的增量，必须带采购单价；流水记 ADJUST（设计的 biz_type 无 INBOUND），unit_cost 为采购单价
 *   <li>ADJUST 调整：非零增量（可负）
 *   <li>STOCKTAKE 盘点：数量为实盘可售数，可售 = 实盘 − 预占 − 已扣减未出库
 *   <li>DAMAGE 报损：正数，从可售转入残次（之后用处置单处理）；流水记 ADJUST
 *   <li>SCRAP / RTV / LIQUIDATE / HAZMAT_DISPOSAL 残次处置：正数，只减残次
 *   <li>OPENING 期初库存（切片 D2，变更 iteration-4 #405）：同 INBOUND（数量可为 0：只给已在库的无成本数量定价），必须带单价；
 *       只能经 StockManageApi.recordOpeningBalance 提交并当场确认，每个仓只允许一次；流水记 ADJUST
 * </ul>
 *
 * <p>记账（切片 D2，变更 iteration-4 #403–#405）：INBOUND / OPENING 按单价、ADJUST / STOCKTAKE / DAMAGE 按移动加权成本发
 * StockValueChanged；残次处置不发（残次按零账面，报损或残次退货时已转入损失）。
 */
public enum AdjustmentType {
    INBOUND(StockBizType.ADJUST),
    ADJUST(StockBizType.ADJUST),
    STOCKTAKE(StockBizType.STOCKTAKE),
    DAMAGE(StockBizType.ADJUST),
    SCRAP(StockBizType.SCRAP),
    RTV(StockBizType.RTV),
    LIQUIDATE(StockBizType.LIQUIDATE),
    HAZMAT_DISPOSAL(StockBizType.HAZMAT_DISPOSAL),
    OPENING(StockBizType.ADJUST);

    private final StockBizType bizType;

    AdjustmentType(StockBizType bizType) {
        this.bizType = bizType;
    }

    public StockBizType bizType() {
        return bizType;
    }

    public static AdjustmentType parse(String s) {
        try {
            return valueOf(s);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(
                    InventoryError.INV_QUANTITY_INVALID,
                    MessageText.variant(InventoryError.INV_QUANTITY_INVALID, "adjustmentType"));
        }
    }

    /** 提交时校验数量（业务上只允许整数）与单价。 */
    public void validate(BigDecimal quantity, BigDecimal unitCost) {
        if (quantity == null || !isWhole(quantity)) {
            throw new BizException(
                    InventoryError.INV_QUANTITY_INVALID,
                    MessageText.variant(InventoryError.INV_QUANTITY_INVALID, "wholeNumber"));
        }
        boolean ok = switch (this) {
            case ADJUST -> quantity.signum() != 0;
            case STOCKTAKE, OPENING -> quantity.signum() >= 0;
            default -> quantity.signum() > 0;
        };
        if (!ok) {
            throw new BizException(InventoryError.INV_QUANTITY_INVALID);
        }
        if (isCostReceipt() && (unitCost == null || unitCost.signum() < 0)) {
            throw new BizException(
                    InventoryError.INV_QUANTITY_INVALID,
                    MessageText.variant(InventoryError.INV_QUANTITY_INVALID, "unitCostRequired"));
        }
    }

    /** 确认时按当前库存计算增量。 */
    public StockDelta delta(StockLevels current, BigDecimal quantity) {
        return switch (this) {
            case INBOUND, ADJUST, OPENING -> StockDelta.available(quantity);
            case STOCKTAKE ->
                StockDelta.available(current.availableAfterStocktake(quantity).subtract(current.available()));
            case DAMAGE -> new StockDelta(quantity.negate(), BigDecimal.ZERO, BigDecimal.ZERO, quantity);
            case SCRAP, RTV, LIQUIDATE, HAZMAT_DISPOSAL -> StockDelta.defective(quantity.negate());
        };
    }

    /** 残次处置类（流水按移动加权成本记 unit_cost，供账本确认处置损失）。 */
    public boolean isDisposal() {
        return this == SCRAP || this == RTV || this == LIQUIDATE || this == HAZMAT_DISPOSAL;
    }

    /** 按单价收货、更新移动加权成本的类型（采购入库与期初库存）。 */
    public boolean isCostReceipt() {
        return this == INBOUND || this == OPENING;
    }

    public static boolean isWhole(BigDecimal q) {
        return q.stripTrailingZeros().scale() <= 0;
    }
}
