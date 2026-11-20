package com.yuanyuan.spi.supply;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 供应商订单的当前视图（查询、对账用）。
 *
 * @param ref 引用
 * @param status 标准状态
 * @param rawStatus 供应商原始状态码（排查用）
 * @param cost 实际成本（未确定时为 null）。待付款（{@link SupplierOrderStatus#AWAITING_PAYMENT}）时可给出供应商已定的应付拆分，合计必须等于
 *     {@link SubmitOutcome.AwaitingPayment#payable()}：平台付款前据此分开校验货款与运费（预询过运费的采购单），不给则只比总额
 * @param shipments 已知的运单
 * @param updatedAt 供应商侧最后更新时间（未知为 null）
 * @param attributes 供应商专属字段
 */
public record SupplierOrderView(
        SupplierOrderRef ref,
        SupplierOrderStatus status,
        String rawStatus,
        CostBreakdown cost,
        List<SupplierShipment> shipments,
        Instant updatedAt,
        Map<String, String> attributes) {

    public SupplierOrderView {
        Models.required(ref, "view.ref");
        Models.required(status, "view.status");
        rawStatus = Models.orEmpty(rawStatus);
        shipments = Models.list(shipments);
        attributes = Models.attrs(attributes);
    }

    public Optional<CostBreakdown> costIfKnown() {
        return Optional.ofNullable(cost);
    }
}
