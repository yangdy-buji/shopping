package com.yuanyuan.inventory.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 直发采购成本（平台 SPI S11，platform-spi #923）：供应商虚拟仓出库不记库存成本（S1），买家把直发商品退到平台仓、验收可售时没有成本可用。订阅
 * {@code SupplierCostIncurred} 按 (发货单, 订单行) 留下采购货款单价（不含发给买家的运费），供 {@link StockReturns#restore} 计价；
 * 虚拟仓自身仍不记库存价值。重放与乱序由唯一键加 occurred_at 比较处理。
 */
@Component
class DropshipCostListener {

    private final InventoryMiscMapper misc;
    private final IdGenerator ids;
    private final StockLedger ledger;

    DropshipCostListener(InventoryMiscMapper misc, IdGenerator ids, StockLedger ledger) {
        this.misc = misc;
        this.ids = ids;
        this.ledger = ledger;
    }

    @ApplicationModuleListener
    void on(SupplierCostIncurred e) {
        if (e.deliveryNo() == null || e.orderNo() == null || e.lines() == null) {
            return;
        }
        LocalDateTime at = LocalDateTime.ofInstant(e.occurredAt(), ZoneOffset.UTC);
        for (Cost c : byItem(e).values()) {
            misc.upsertDropshipCost(
                    ids.nextId(),
                    e.deliveryNo(),
                    c.itemId(),
                    e.orderNo(),
                    c.offerId(),
                    e.poNo(),
                    c.quantity(),
                    c.amount().divide(c.quantity(), 4, RoundingMode.HALF_UP),
                    c.currency(),
                    at,
                    ledger.now());
        }
    }

    record Cost(long itemId, long offerId, BigDecimal quantity, BigDecimal amount, String currency) {}

    /** 按订单行合并（同一行拆成多个采购行时按件数加权）；旧事件没有货款单价时退回每件实付。 */
    static Map<Long, Cost> byItem(SupplierCostIncurred e) {
        Map<Long, Cost> out = new LinkedHashMap<>();
        for (SupplierCostIncurred.Line l : e.lines()) {
            Money unit = l.goodsUnitCost() != null ? l.goodsUnitCost() : l.unitCost();
            if (unit == null || l.quantity() <= 0) {
                continue;
            }
            BigDecimal q = BigDecimal.valueOf(l.quantity());
            out.merge(
                    l.itemId(),
                    new Cost(
                            l.itemId(),
                            l.offerId(),
                            q,
                            unit.amount().multiply(q),
                            unit.currency().getCurrencyCode()),
                    (a, b) -> new Cost(
                            a.itemId(),
                            a.offerId(),
                            a.quantity().add(b.quantity()),
                            a.amount().add(b.amount()),
                            a.currency()));
        }
        return out;
    }
}
