package com.yuanyuan.inventory.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 库存唯一订阅的事件（库存与仓储“领域事件”）：实物 offer（GOODS）的 CREATED 且已绑定产品、或 PRODUCT_BOUND 时，
 * 在商家默认仓建 0 库存行（按 offer_id + warehouse_id 幂等），写一条 INIT 流水；不发 StockChanged（0 库存仍是无货）。
 * DELETED（后台删除商品）时该 offer 的库存行从后台列表与预警隐藏，行与流水保留。
 * 一期单仓不按 offer 配送方选 operator_type，固定用 PLATFORM 默认仓。
 */
@Component
class OfferStockListener {

    static final String CONSUMER = "inventory.initStock";
    private static final Logger log = LoggerFactory.getLogger(OfferStockListener.class);

    private final ConsumedEventGuard guard;
    private final Warehouses warehouses;
    private final StockLedger ledger;
    private final StockMapper stocks;

    OfferStockListener(ConsumedEventGuard guard, Warehouses warehouses, StockLedger ledger, StockMapper stocks) {
        this.guard = guard;
        this.warehouses = warehouses;
        this.ledger = ledger;
        this.stocks = stocks;
    }

    @ApplicationModuleListener
    void on(OfferChanged event) {
        if (event.changeType() == OfferChangeType.DELETED) {
            // 重复执行结果相同，不需要去重
            stocks.markOfferDeleted(event.offerId());
            return;
        }
        if (!needsStockRow(event) || !guard.firstTime(event.eventId(), CONSUMER)) {
            return;
        }
        WarehouseRow wh = warehouses.defaultFor(event.sellerId());
        if (wh == null) {
            // 抛异常会让事件无限重试；没有默认仓是配置问题，记录告警后跳过
            log.warn(
                    "seller {} has no default warehouse; skip stock row for offer {}",
                    event.sellerId(),
                    event.offerId());
            return;
        }
        StockLedger.Created c = ledger.createZeroRow(event.sellerId(), event.offerId(), event.productId(), wh.id);
        if (c.created()) {
            ledger.apply(
                    c.row(),
                    StockBizType.INIT,
                    String.valueOf(event.offerId()),
                    List.of(new StockLedger.Part(event.offerId(), StockDelta.ZERO)),
                    StockOrderService.SYSTEM,
                    "OfferChanged." + event.changeType(),
                    null);
        }
    }

    static boolean needsStockRow(OfferChanged e) {
        if (!"GOODS".equals(e.productType()) || e.productId() == null) {
            return false;
        }
        return e.changeType() == OfferChangeType.CREATED || e.changeType() == OfferChangeType.PRODUCT_BOUND;
    }
}
