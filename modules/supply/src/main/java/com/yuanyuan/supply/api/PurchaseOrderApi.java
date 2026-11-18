package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 采购单（履约 S6 调用；依赖方向 fulfillment → supply :: api 单向，结果经 events.supply 回报，待定 S3-1）。全部幂等。
 *
 * <ul>
 *   <li>{@link #createForDelivery}：幂等键 deliveryNo；按绑定路由（同一供应商 + 同一虚拟仓合并为一张），只落库，提交在 worker 上异步做
 *       （supply.po-submit）。同一发货单已有采购单时返回当前那张（换源后为最新一张）。没有可用货源抛 {@code SUP_NO_SOURCE}。
 *   <li>{@link #requestCancel}：幂等键 requestNo。PENDING 直接作废返回 VOIDED；已提交的返回 PENDING，供应商侧取消（有取消能力时调接口，
 *       没有时开人工拦截工单）有结果后发 {@code PurchaseOrderCancelResolved}；已发货的返回 PENDING 并立即发失败结果。没有采购单返回 NOT_FOUND。
 *   <li>{@link #updateShipTo}：幂等键 changeNo。PENDING 直接改快照；已提交且供应商声明 ADDRESS_UPDATE_AFTER_SUBMIT 时同步调 updateAddress，
 *       否则 REJECTED_SUBMITTED；新版本号不大于当前版本（且不是同一 changeNo 的重放）返回 VERSION_MISMATCH。
 * </ul>
 */
public interface PurchaseOrderApi {

    PurchaseOrderView createForDelivery(CreatePurchaseOrderCommand cmd);

    CancelResult requestCancel(CancelCommand cmd);

    AddressResult updateShipTo(UpdateShipToCommand cmd);

    PurchaseOrderView get(String poNo);

    /** 订单下全部采购单（含被换掉的），按创建先后。 */
    List<PurchaseOrderView> listByOrder(String orderNo);

    /** @param itemId 订单行；quantity 平台件数 */
    record Line(long itemId, long offerId, int quantity) {}

    /**
     * @param bizCode 订单的业务身份（如 dropship.self.vsmall.2c），采购单沿用
     * @param warehouseId 发货单的仓（供应商虚拟仓）
     * @param promisedShipBy 对买家承诺的最晚发货时间，可空
     */
    record CreatePurchaseOrderCommand(
            String deliveryNo,
            String fulfillmentNo,
            String orderNo,
            long sellerId,
            long warehouseId,
            List<Line> lines,
            ShipToDto shipTo,
            int addressVersion,
            Instant promisedShipBy,
            String bizCode) {}

    record CancelLine(long itemId, int quantity) {}

    /** @param requestNo 拦截请求号（售后单号） */
    record CancelCommand(String requestNo, String deliveryNo, List<CancelLine> lines) {}

    enum CancelDecision {
        /** 已同步作废（未提交），视同拦截成功。 */
        VOIDED,
        /** 已提交，结果经 PurchaseOrderCancelResolved 异步回报。 */
        PENDING,
        /** 该发货单没有采购单。 */
        NOT_FOUND
    }

    record CancelResult(CancelDecision decision, String poNo) {}

    record UpdateShipToCommand(String changeNo, String deliveryNo, ShipToDto shipTo, int newAddressVersion) {}

    enum AddressDecision {
        UPDATED,
        /** 已提交给供应商且不支持提交后改址。 */
        REJECTED_SUBMITTED,
        VERSION_MISMATCH,
        NOT_FOUND
    }

    record AddressResult(AddressDecision decision, String poNo) {}

    /**
     * @param status PurchaseOrderStatus 名称
     * @param addressUpdatable 现在改址能否生效（PENDING，或供应商声明 ADDRESS_UPDATE_AFTER_SUBMIT 且未发货）
     * @param actualTotal 受理后的实付，之前为空
     */
    record PurchaseOrderView(
            String poNo,
            String deliveryNo,
            String orderNo,
            int routeSeq,
            long supplierId,
            String providerCode,
            String connectionId,
            String status,
            Money expectedTotal,
            Money maxAcceptableTotal,
            Money actualTotal,
            int addressVersion,
            boolean addressUpdatable,
            String rejectCode,
            Instant promisedShipBy,
            Instant createdAt,
            List<PoLineView> lines,
            String bizCode) {}

    record PoLineView(
            long itemId,
            long offerId,
            long bindingId,
            String extVariantId,
            int orderQty,
            int sourceQty,
            Money expectedUnitCost,
            Money actualUnitCost) {}
}
