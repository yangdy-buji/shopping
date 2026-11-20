package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.CancelOutcome;
import com.yuanyuan.spi.supply.CancelReason;
import com.yuanyuan.spi.supply.OrderPort;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 下单与查询：submit → {@link CjSubmitFlow}；get → {@code getOrderDetail}；getBatch → {@code getOrderDetailBatch}（每批 ≤ 100）；
 * findByExternalRef → {@code order/list?orderNumber=}（不耗积分）；cancel 只对付款前的单：CREATED / IN_CART 调 {@code deleteOrder}，UNPAID 不付款即作废
 * （CJ 不允许删除待付款订单，过了付款期限自动关闭；平台不再付款，按已取消返回，platform-spi #366），已付款 REFUSED（不声明付款后取消）。
 */
final class CjOrderPort implements OrderPort {

    static final int BATCH = 100;

    private final CjHttp http;
    private final CjSubmitFlow flow;

    CjOrderPort(CjHttp http, CjSubmitFlow flow) {
        this.http = http;
        this.flow = flow;
    }

    @Override
    public SubmitOutcome submit(CallContext ctx, PurchaseOrderRequest req, AdapterState state) {
        return flow.submit(http.session(ctx), req, CjState.of(state));
    }

    @Override
    public SupplierOrderView get(CallContext ctx, SupplierOrderRef ref) {
        JsonNode o = CjOrders.detail(http.session(ctx), ref.supplierOrderId())
                .orElseThrow(() -> SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "cj order not found"));
        return CjOrders.view(o, ref.purchaseOrderNo(), List.of());
    }

    @Override
    public List<SupplierOrderView> getBatch(CallContext ctx, List<SupplierOrderRef> refs) {
        CjHttp.Session s = http.session(ctx);
        Map<String, SupplierOrderRef> byId = new HashMap<>();
        refs.forEach(r -> byId.put(r.supplierOrderId(), r));
        List<SupplierOrderView> out = new ArrayList<>();
        for (int i = 0; i < refs.size(); i += BATCH) {
            ObjectNode body = CjCodec.object();
            var ids = body.putArray("orderIds");
            refs.subList(i, Math.min(refs.size(), i + BATCH)).forEach(r -> ids.add(r.supplierOrderId()));
            JsonNode d = s.require(
                    s.post("getOrderDetailBatch", "shopping/order/getOrderDetailBatch", body, 0, false),
                    "getOrderDetailBatch",
                    false);
            for (JsonNode o : CjCodec.list(d)) {
                SupplierOrderRef ref = byId.get(CjOrders.orderIdOf(o));
                if (ref != null) {
                    out.add(CjOrders.view(o, ref.purchaseOrderNo(), List.of()));
                }
            }
        }
        return out;
    }

    @Override
    public Optional<SupplierOrderView> findByExternalRef(CallContext ctx, String purchaseOrderNo) {
        return CjOrders.byOrderNumber(http.session(ctx), purchaseOrderNo)
                .map(o -> CjOrders.view(o, purchaseOrderNo, List.of()));
    }

    @Override
    public CancelOutcome cancel(CallContext ctx, SupplierOrderRef ref, CancelReason reason) {
        CjHttp.Session s = http.session(ctx);
        Optional<JsonNode> found = CjOrders.detail(s, ref.supplierOrderId());
        if (found.isEmpty()) {
            return CancelOutcome.cancelled();
        }
        String status = CjCodec.upper(CjOrders.status(found.get()));
        if (CjStatusMapping.cancelled(status)) {
            return CancelOutcome.cancelled();
        }
        if (CjStatusMapping.paid(status)) {
            return CancelOutcome.refused("cj order already paid (" + status + ")");
        }
        if ("UNPAID".equals(status)) {
            return new CancelOutcome(CancelOutcome.Result.CANCELLED, "unpaid cj order left to expire");
        }
        CjHttp.CjResponse r = s.delete(
                "deleteOrder", "shopping/order/deleteOrder", CjHttp.query("orderId", ref.supplierOrderId()), 0, true);
        if (r.ok() || r.code() == CjErrors.ORDER_NOT_FOUND) {
            return CancelOutcome.cancelled();
        }
        if (r.code() == CjErrors.ORDER_DELETE_FAILED) {
            return CancelOutcome.refused("cj refused to delete the order");
        }
        throw r.error("deleteOrder", true);
    }
}
