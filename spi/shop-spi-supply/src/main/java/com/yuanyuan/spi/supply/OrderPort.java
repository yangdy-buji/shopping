package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;
import java.util.Optional;

/**
 * 下单：可续传的多步协议（供应链页「下单：可续传的多步协议」）。
 *
 * <p>方法与能力：{@link #findByExternalRef} 需要 {@link SupplierCapability#ORDER_LOOKUP_BY_EXTERNAL_REF}（没声明时可以抛 {@code UNSUPPORTED}，
 * 平台对结果未知的提交转人工）；{@link #getBatch} 没声明 {@link SupplierCapability#ORDER_BATCH_QUERY} 时可以逐单查询或抛 {@code UNSUPPORTED}
 * （平台改为逐单 {@link #get}）；{@link #cancel} 需要 {@code ORDER_CANCEL_BEFORE_PAYMENT} 或 {@code ORDER_CANCEL_AFTER_PAYMENT}；
 * {@link #updateAddress} 需要 {@link SupplierCapability#ADDRESS_UPDATE_AFTER_SUBMIT}；没声明的抛 {@code UNSUPPORTED}（缺省实现即是）。
 *
 * <p>经熔断的只有 {@link #submit}：查询类即使熔断打开也必须能发出去（结果未知后要对账）。
 */
public interface OrderPort {

    /**
     * 提交或续传。第一次传 {@link AdapterState#EMPTY}，之后传上次结果里的状态。同一 {@code purchaseOrderNo} 无论调用多少次只产生一个供应商订单
     * （包用它作为供应商侧的外部单号或幂等键）。请求可能已到达供应商但不知道结果时抛 {@code UNKNOWN_OUTCOME}。
     */
    @SpiOperation(breaker = true, timeoutMs = SupplyTimeouts.WRITE_MS)
    SubmitOutcome submit(CallContext ctx, PurchaseOrderRequest req, AdapterState state);

    /** 查一个供应商订单；不存在抛 {@code INVALID_REQUEST}（{@link SupplyReasons#NOT_FOUND}）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    SupplierOrderView get(CallContext ctx, SupplierOrderRef ref);

    /** 批量查询（对账）；不存在的引用不出现在结果里。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.BATCH_MS)
    List<SupplierOrderView> getBatch(CallContext ctx, List<SupplierOrderRef> refs);

    /** 按平台采购单号反查（结果未知后的对账）：确定没有时返回空；拆单时返回其中任意一个，其余经 {@link #get} 或事件得知。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    Optional<SupplierOrderView> findByExternalRef(CallContext ctx, String purchaseOrderNo);

    @SpiOperation(timeoutMs = SupplyTimeouts.WRITE_MS)
    default CancelOutcome cancel(CallContext ctx, SupplierOrderRef ref, CancelReason reason) {
        throw SpiException.unsupported("cancel");
    }

    @SpiOperation(timeoutMs = SupplyTimeouts.WRITE_MS)
    default AddressOutcome updateAddress(CallContext ctx, SupplierOrderRef ref, ShipTo newAddress) {
        throw SpiException.unsupported("updateAddress");
    }
}
