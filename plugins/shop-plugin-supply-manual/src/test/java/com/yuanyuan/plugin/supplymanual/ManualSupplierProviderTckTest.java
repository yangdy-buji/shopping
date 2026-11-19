package com.yuanyuan.plugin.supplymanual;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.tck.supply.SupplierProviderTck;
import java.util.List;
import java.util.Map;

/**
 * 人工供应商的货源 TCK（S4 验收）。运营录入用 {@link #externalProgress} 模拟：等待人工时「运营」接单，供应商订单号由采购单号确定地推出
 * （同一采购单重提得到同一个订单）。故障注入钩子（429 / 5xx / 鉴权 / 结果未知）对不访问外部的包不适用，相应用例按 TCK 的机制跳过。
 */
class ManualSupplierProviderTckTest extends SupplierProviderTck {

    @Override
    protected List<PurchaseLine> sampleLines() {
        return List.of(new PurchaseLine("1", "MANUAL-SKU-1", 2, Money.usd("4.50"), Map.of()));
    }

    @Override
    protected AdapterState externalProgress(PurchaseOrderRequest req, AdapterState state) {
        if (!state.json().contains(ManualState.WAITING_OPERATOR)) {
            return state;
        }
        return AdapterState.of("{\"stage\":\"ACCEPTED_BY_OPERATOR\",\"extOrderId\":\"EXT-"
                + req.purchaseOrderNo() + "\",\"actualTotal\":\""
                + req.expectedTotal().amount().toPlainString()
                + "\",\"currency\":\"USD\"}");
    }
}
