package com.yuanyuan.settlement.application;

import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.inventory.ReturnRestocked;
import com.yuanyuan.events.inventory.StockValueChanged;
import com.yuanyuan.settlement.domain.InventoryPostingRules;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.PostingRules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 自营 COGS（检查表 D3 用户决定入账；资金与结算 §5；变更 iteration-4 #400）。结算不调用库存，成本全部来自事件负载：
 * <ul>
 *   <li>PackageShipped（履约在出库同一事务内从库存 SHIP 流水读出移动加权成本带入行）：借 SELF_COGS、贷 INVENTORY_ASSET，凭证 COGS / 包裹号。
 *       成本按包裹出库确认（补发包裹同样出库记成本），与收入确认时点（子单 allShipped 或签收）可能有时间差
 *   <li>ReturnRestocked（库存在退货入仓时按该订单行原出库成本发出）：可售时借 INVENTORY_ASSET、贷 SELF_COGS（直发行贷 DROPSHIP_COGS，S11）；残次不冲回
 *   <li>StockValueChanged（切片 D2）：采购入库、期初、盘点、报损等库存价值变动，INVENTORY_ASSET 对 PURCHASE_PAYABLE / OPENING_BALANCE_EQUITY /
 *       INVENTORY_GAIN_LOSS
 * </ul>
 * 没有成本记录的行记 0 并打告警日志（只含包裹号与 offerId），运营补录入库单价后的出库才有成本；工作台待办“库存缺成本”（库存模块）提示补录。
 * 凭证以来源 eventId 幂等（uk_source_event）。只处理自营。
 */
@Component
class CogsLedgerListener {

    private static final Logger log = LoggerFactory.getLogger(CogsLedgerListener.class);

    private final LedgerService ledger;

    private final SupplyLedgerListener dropship;

    CogsLedgerListener(LedgerService ledger, SupplyLedgerListener dropship) {
        this.ledger = ledger;
        this.dropship = dropship;
    }

    @ApplicationModuleListener
    void on(PackageShipped e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID) {
            return;
        }
        // 直发包裹（虚拟仓出库无库存成本）的成本按采购单实付另行确认（SupplyLedgerListener，S7），不告警
        if (e.lines() != null && !SupplyLedgerListener.isDropship(e.bizCode())) {
            for (PackageLineBrief l : e.lines()) {
                if (l.cost() == null) {
                    log.warn(
                            "COGS missing: package {} offer {} shipped without cost, booked as 0",
                            e.packageNo(),
                            l.offerId());
                }
            }
        }
        Journal j = InventoryPostingRules.forShipmentCost(e);
        if (j != null) {
            ledger.post(j.withBizCode(ledger.bizCodeOf(e.bizCode(), e.orderNo(), e.parentOrderNo())));
        }
    }

    @ApplicationModuleListener
    void on(ReturnRestocked e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID || !e.resellable()) {
            return;
        }
        if (e.cost() == null) {
            log.warn(
                    "COGS reversal skipped: aftersale {} offer {} restocked without shipped cost",
                    e.aftersaleNo(),
                    e.offerId());
            return;
        }
        Journal j = ReturnRestocked.COST_SUPPLIER.equals(e.costSource())
                ? InventoryPostingRules.forDropshipReturnRestocked(e, dropship.costBooked(e.orderNo(), e.itemId()))
                : InventoryPostingRules.forReturnRestocked(e);
        if (j != null) {
            ledger.post(j.withBizCode(ledger.bizCodeOf(null, e.orderNo())));
        }
    }

    /**
     * 库存价值变动（切片 D2，变更 iteration-4 #403–#406）：采购入库、期初、盘点 / 调整、报损、首次定价补记 → 借 / 贷 INVENTORY_ASSET，
     * 对方科目见 {@link PostingRules#forStockValue}。eventId 幂等。
     */
    @ApplicationModuleListener
    void on(StockValueChanged e) {
        Journal j = InventoryPostingRules.forStockValue(e);
        if (j != null) {
            // 库存价值变动与订单无关（含退货入库的价值调整，按库存口径），biz_code 留空（变更 platform-spi #47）
            ledger.post(j);
        }
    }
}
