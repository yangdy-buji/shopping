package com.yuanyuan.spi.supply;

import java.util.Map;

/**
 * 供应商订单的引用。平台落库，之后查询、付款、取消、改址都带回。
 *
 * @param supplierOrderId 供应商订单 id
 * @param purchaseOrderNo 对应的平台采购单号
 * @param attributes 供应商专属的辅助标识（如 CJ 的 orderNum）
 */
public record SupplierOrderRef(String supplierOrderId, String purchaseOrderNo, Map<String, String> attributes) {

    public SupplierOrderRef {
        Models.text(supplierOrderId, "ref.supplierOrderId");
        Models.text(purchaseOrderNo, "ref.purchaseOrderNo");
        attributes = Models.attrs(attributes);
    }

    public static SupplierOrderRef of(String supplierOrderId, String purchaseOrderNo) {
        return new SupplierOrderRef(supplierOrderId, purchaseOrderNo, Map.of());
    }
}
