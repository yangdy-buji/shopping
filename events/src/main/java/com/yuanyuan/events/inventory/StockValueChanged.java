package com.yuanyuan.events.inventory;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 库存价值变动（inventory-events，切片 D2，变更 iteration-4 #403–#406）：永续盘存下除出库（PackageShipped 带成本）与退货冲回
 * （ReturnRestocked）之外、改变“在库数量 × 移动加权成本”的库存动作。库存在确认调整单（入库、期初、调整、盘点、报损）或退货入仓的同一事务内发出，
 * 金额由库存按 offer_cost 算好（结算不能调用库存）。按调整单只发一次（随确认幂等）；退货补记按 (售后单号, 订单行, 仓) 只发一次。
 * 订阅：settlement（自营：借 / 贷 INVENTORY_ASSET，对方科目按 reason）。bizNo = 调整单号或售后单号。
 *
 * @param source 来源：调整单类型（INBOUND / OPENING / ADJUST / STOCKTAKE / DAMAGE）或 RETURN（退货入仓）
 * @param lines 只含金额非零的行；全部为零时不发事件
 */
public record StockValueChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long sellerId,
        String source,
        List<Line> lines,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public StockValueChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 采购入库：借 INVENTORY_ASSET、贷应付采购款。 */
    public static final String PURCHASE = "PURCHASE";
    /** 期初库存：借 INVENTORY_ASSET、贷期初权益。 */
    public static final String OPENING = "OPENING";
    /** 盘盈 / 盘亏、数量调整：按移动加权成本，对方科目为存货盘盈盘亏。 */
    public static final String COUNT = "COUNT";
    /** 报损（可售转残次）：残次按零账面，转入存货损失。 */
    public static final String DAMAGE = "DAMAGE";
    /**
     * 首次定价补记：没有成本记录时已在库的数量（经调整 / 盘点进来、或出库时无成本的退货）在第一次取得单价时按该单价计价；
     * 期初录入时对方科目为期初权益，其他为存货盘盈盘亏。
     */
    public static final String COST_ADOPTION = "COST_ADOPTION";

    /**
     * @param quantity 在库数量（available + locked + committed）的变化，带符号；COST_ADOPTION 为被计价的已在库数量
     * @param unitCost 计价单价（入库 / 期初为单价，其余为当时的移动加权成本，4 位小数）
     * @param amount 价值变化，带符号（正数 = 库存价值增加），quantity × unitCost 按 Money 规则取 2 位
     */
    public record Line(
            long offerId, long warehouseId, String reason, BigDecimal quantity, BigDecimal unitCost, Money amount) {}
}
