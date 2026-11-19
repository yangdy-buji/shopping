package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 人工供应商的运营录入（平台 SPI 计划 S4；调用方 web-admin「供应链 → 人工采购单」，审计由调用方记）。只对提供方为 {@value #PROVIDER} 的采购单生效，
 * 录入操作受开关 {@code supply.manual} 控制（关闭时 {@code SUP_MANUAL_DISABLED}，列表照常）。
 *
 * <p>接单与拒单不直接改状态：写进采购单的续传状态后立即续传一次（人工包无状态，按状态给出受理 / 拒单，核心照常受理并发
 * {@code PurchaseOrderAccepted}、{@code SupplierCostIncurred}，或按原因换源）。录入运单号走与 Webhook 相同的发货登记（发
 * {@code SupplierShipmentCreated}），签收是承运商追踪之外的兜底。全部幂等：重复接单（同一供应商订单号与实付）、同一运单号、已签收直接返回当前视图。
 */
public interface ManualFulfillmentApi {

    /** 人工供应商的提供方 code（接入包 shop-plugin-supply-manual）。 */
    String PROVIDER = "manual";

    /** 列表；收件信息只给掩码（姓名首字母、州、邮编前 3 位）。 */
    List<ManualPoView> list(ManualTab tab, int limit);

    ManualPoView get(String poNo);

    /** 收件信息明文（只给持有 supply:operate 的运营，调用方写审计）。 */
    ShipToDto shipTo(String poNo);

    ManualPoView accept(AcceptCommand cmd);

    ManualPoView ship(ShipCommand cmd);

    ManualPoView markDelivered(DeliveredCommand cmd);

    ManualPoView reject(RejectCommand cmd);

    /**
     * 运营维护人工货源的库存（人工供应商没有库存端口与推送；供应链页「通用性验证」：运营维护）：与 Webhook、定时拉取同一路径——写货源库存、
     * 按绑定同步虚拟仓可售数（S1 公式：可售 = 报告数 − 安全水位，默认水位 max(5, 报告数 × 10%)）、发 SupplierStockChanged。每次录入是一次新观测
     * （以当前时间为观测时间，不去重）。
     */
    StockReport reportStock(StockCommand cmd);

    /** @param available 供应商告知的现货件数（货源件数，0–1,000,000） */
    record StockCommand(long supplierId, String extVariantId, long available, long operatorId) {}

    /** @param syncedBindings 同步了虚拟仓可售数的绑定数 */
    record StockReport(long supplierId, String extVariantId, long available, int syncedBindings) {}

    /** 页签。 */
    enum ManualTab {
        /** 待接单：待提交、提交中（等待人工）。 */
        AWAITING_ACCEPT,
        /** 待发货：已受理、履约中。 */
        AWAITING_SHIPMENT,
        /** 已发货：已发货、已签收。 */
        SHIPPED
    }

    /**
     * @param extOrderId 供应商侧订单号，可空（空时为 MAN-采购单号）；只能含字母、数字与 . _ -，最长 64
     * @param actualTotal 实付（USD，非负），可空（空时取预期总额）
     */
    record AcceptCommand(String poNo, String extOrderId, Money actualTotal, long operatorId) {}

    /**
     * @param carrierCode 平台承运商编码（后台下拉来自履约的承运商字典，web-admin 校验），直接作为事件的 carrierCode，不经承运商映射
     * @param carrierName 供应商写的承运商名称（展示与排查），可空（空时同 carrierCode）
     * @param lines 本包裹的订单行与平台件数；空 = 采购单全部行（部分发货时逐行填写）
     */
    record ShipCommand(
            String poNo,
            String carrierCode,
            String carrierName,
            String trackingNo,
            List<ShipLine> lines,
            long operatorId) {}

    record ShipLine(long itemId, int quantity) {}

    record DeliveredCommand(String poNo, long operatorId) {}

    /** @param reasonCode 拒单原因（RejectReasonCode 名称：OUT_OF_STOCK、ADDRESS_UNREACHABLE、PRICE_CHANGED、PRODUCT_DELISTED、OTHER） */
    record RejectCommand(String poNo, String reasonCode, long operatorId) {}

    /**
     * @param status PurchaseOrderStatus 名称
     * @param stage 人工进度：WAITING_OPERATOR（待接单）、ACCEPTED_BY_OPERATOR / REJECTED_BY_OPERATOR（已录入、待续传），其他为空
     * @param shipToMasked 掩码后的收件人（如「J*** · CA 941**」）
     */
    record ManualPoView(
            String poNo,
            String deliveryNo,
            String orderNo,
            long supplierId,
            String supplierName,
            String connectionId,
            String status,
            String stage,
            String extOrderId,
            Money expectedTotal,
            Money actualTotal,
            String shipToMasked,
            String shipToState,
            List<ManualPoLine> lines,
            List<ManualShipment> shipments,
            Instant promisedShipBy,
            Instant createdAt,
            Instant submittedAt,
            Instant acceptedAt,
            Instant shippedAt,
            Instant deliveredAt,
            String rejectCode) {}

    record ManualPoLine(
            long itemId, long offerId, String extVariantId, int orderQty, int sourceQty, Money expectedUnitCost) {}

    record ManualShipment(
            String trackingNo, String carrierCode, String carrierName, String status, Instant shippedAt) {}
}
