package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.inventory.StockValueChanged;
import com.yuanyuan.inventory.domain.MovingAverageCost;
import com.yuanyuan.inventory.domain.WarehouseType;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 库存计价（永续盘存，切片 D2，变更 iteration-4 #403–#406）：维护 offer_cost 移动加权成本，并把改变“在库数量 × 均价”的动作发成
 * StockValueChanged 供结算记 INVENTORY_ASSET。出库（PackageShipped 带成本）与退货冲回（ReturnRestocked）不经这里。
 * 供应商虚拟仓不记库存价值（供应链 S1）：在手数量不含虚拟仓（StockMapper.onHand），也不为虚拟仓发 StockValueChanged。
 * 不开事务，随调用方事务；调用前库存行须已加锁（同一 offer 的计价由行锁串行化）。
 */
@Component
class StockValuation {

    private final StockMapper stocks;
    private final InventoryMiscMapper misc;
    private final StockLedger ledger;
    private final ApplicationEventPublisher events;

    StockValuation(StockMapper stocks, InventoryMiscMapper misc, StockLedger ledger, ApplicationEventPublisher events) {
        this.stocks = stocks;
        this.misc = misc;
        this.ledger = ledger;
        this.events = events;
    }

    /**
     * 按单价收货（采购入库、期初、可售退货按原出库成本回到均价）：在数量变更之前调用，在手数量取变更前的全仓 available + locked + committed。
     * 已有成本行时加行锁读旧均价重算；没有时尝试建行（首次定价），不能先对不存在的行 SELECT … FOR UPDATE（间隙锁死锁）。
     *
     * @return 第一次定价时被一并计价的已在库数量（没有旧成本且在手 > 0），否则 0
     */
    BigDecimal receive(long offerId, long sellerId, BigDecimal quantity, BigDecimal unitCost) {
        BigDecimal onHand = stocks.onHand(offerId);
        LocalDateTime now = ledger.now();
        BigDecimal unit = unitCost.setScale(4, RoundingMode.HALF_UP);
        // 先普通读：已有成本行直接加行锁（不走 INSERT IGNORE，避免重复键 S 锁再升级 X 锁的死锁）；没有才尝试建行
        if (misc.avgCost(offerId) == null
                && misc.insertCostIfAbsent(
                                offerId, sellerId, unit, onHand.add(quantity), SiteContext.currencyCode(), now)
                        == 1) {
            return onHand.signum() > 0 ? onHand : BigDecimal.ZERO;
        }
        MovingAverageCost.Receipt r = MovingAverageCost.receive(onHand, misc.lockAvgCost(offerId), quantity, unitCost);
        if (quantity.signum() != 0) {
            misc.updateCost(offerId, r.newAverage(), onHand.add(quantity), now);
        }
        return r.adoptedQuantity();
    }

    /** 当前移动加权成本；没有成本记录为 null。 */
    BigDecimal average(long offerId) {
        return misc.avgCost(offerId);
    }

    /** 一行价值变动；单价为空或数量为 0 返回 null（不计价）。 */
    static StockValueChanged.Line line(
            long offerId, long warehouseId, String reason, BigDecimal quantity, BigDecimal unitCost) {
        if (unitCost == null || quantity == null || quantity.signum() == 0) {
            return null;
        }
        Money amount = Money.of(quantity.multiply(unitCost), SiteContext.currency());
        return amount.isZero()
                ? null
                : new StockValueChanged.Line(
                        offerId, warehouseId, reason, quantity, unitCost.setScale(4, RoundingMode.HALF_UP), amount);
    }

    /**
     * 发 StockValueChanged（去掉空行；全部为空不发）。供应商虚拟仓的行一律去掉（虚拟仓不记库存价值，供应链 S1、评审页 B6）——
     * 虚拟仓本就拒绝调整单、期初与退货入仓，这里是兜底。
     */
    void publish(String bizNo, long sellerId, String source, List<StockValueChanged.Line> lines) {
        List<StockValueChanged.Line> nonZero = lines.stream()
                .filter(java.util.Objects::nonNull)
                .filter(l -> !WarehouseType.isSupplier(misc.warehouseType(l.warehouseId())))
                .toList();
        if (nonZero.isEmpty()) {
            return;
        }
        events.publishEvent(new StockValueChanged(
                DomainEvent.newEventId(),
                bizNo,
                ledger.now().toInstant(ZoneOffset.UTC),
                sellerId,
                source,
                nonZero,
                BizCoded.NONE));
    }
}
