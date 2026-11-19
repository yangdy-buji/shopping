package com.yuanyuan.fulfillment.application;

import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingRow;
import com.yuanyuan.inventory.api.StockApi;
import java.time.Duration;
import java.time.Instant;

/**
 * 直发发货单（ship_mode = SUPPLIER，平台 SPI 计划 S6）的判定口径：分到供应商虚拟仓（{@code WarehouseBrief.type = SUPPLIER}，S1）的发货单由供应链下采购单，
 * 不打面单、不出库扫描。交接时间 = 支付 + 冷静期（与自营 PER_ORDER 自动打单同一冷静期，不受自动打单开关与截单批次影响）。
 */
final class SupplierShipMode {

    static final String SUPPLIER = "SUPPLIER";
    /** 仓库类型 warehouse.type 的供应商虚拟仓取值（库存 WarehouseType.SUPPLIER，契约里是字符串）。 */
    static final String SUPPLIER_WAREHOUSE = "SUPPLIER";

    private SupplierShipMode() {}

    static boolean isSupplierWarehouse(StockApi.WarehouseBrief w) {
        return w != null && SUPPLIER_WAREHOUSE.equals(w.type());
    }

    static boolean isSupplier(DeliveryOrderRow d) {
        return d != null && SUPPLIER.equals(d.shipMode);
    }

    /** 已交给供应链（有采购单号）。 */
    static boolean handedOff(DeliveryOrderRow d) {
        return isSupplier(d) && d.supplierPoNo != null;
    }

    static Instant handoffAt(FulfillmentSettingRow setting, Instant paidAt) {
        return paidAt.plus(Duration.ofMinutes(setting.coolingMinutes == null ? 30 : setting.coolingMinutes));
    }
}
