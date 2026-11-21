package com.yuanyuan.events.inventory;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 已出库商品退货入仓（inventory-events，一期收尾切片 D，变更 iteration-4 #400）：售后调用 StockApi.restore 且该行出过库（流水 RESTORE /
 * RESTORE_DEFECTIVE，原因 RETURN_INBOUND）时发出；未发货仅退款释放 committed 不发。按 (售后单号, 订单行, 仓) 只发一次（随 restore 幂等）。
 * 订阅：settlement（resellable 时按原出库成本借 INVENTORY_ASSET、贷 SELF_COGS 冲回自营销售成本；残次不冲回，成本留在 COGS 作为损失）。bizNo = aftersaleNo。
 *
 * @param unitCost 原出库单位成本：该订单行历次 SHIP 流水 unit_cost 按数量加权（4 位小数）；从未记成本为空
 * @param cost unitCost × quantity，按 Money 规则取 2 位；unitCost 为空时为空
 * @param resellable true = 回到可售；false = 入残次
 */
public record ReturnRestocked(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long sellerId,
        long itemId,
        long offerId,
        long warehouseId,
        BigDecimal quantity,
        BigDecimal unitCost,
        Money cost,
        boolean resellable,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份为原子单身份（售后在 RestoreCommand 带入 aftersale_order.biz_code；平台 SPI A9，platform-spi #71）；紧凑构造器把 null（A9 之前登记的旧事件、调用方未带）归一为空串。 */
    public ReturnRestocked {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
