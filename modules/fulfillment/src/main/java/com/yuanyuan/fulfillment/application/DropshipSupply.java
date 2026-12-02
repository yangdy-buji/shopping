package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.PurchaseOrderApi.AddressDecision;
import com.yuanyuan.supply.api.PurchaseOrderApi.CancelDecision;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import com.yuanyuan.supply.api.ShipToDto;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 直发发货单与供应链的协作（平台 SPI 计划 S6）：履约调用供应链 {@link PurchaseOrderApi} 的唯一出口（交接、取消、改址、查采购单），
 * 并记指标 {@code shop.fulfillment.dropship{step, outcome, biz}}。日志只带发货单号与采购单号，不带收件信息。
 */
@Component
class DropshipSupply {

    private static final Logger log = LoggerFactory.getLogger(DropshipSupply.class);
    /** 业务身份缺失（存量）时按直发身份交给供应链（供应链要求非空）。 */
    /** 本站点的自营直发身份（变更 cn-#3）。 */
    static String dropshipBiz() {
        return SiteIdentity.dropshipSelf();
    }

    private final PurchaseOrderApi purchaseOrders;
    private final FulfillmentStore s;
    private final ObjectProvider<MeterRegistry> meters;
    private final TransactionTemplate requiresNew;

    DropshipSupply(
            PurchaseOrderApi purchaseOrders,
            FulfillmentStore s,
            ObjectProvider<MeterRegistry> meters,
            PlatformTransactionManager txm) {
        this.purchaseOrders = purchaseOrders;
        this.s = s;
        this.meters = meters;
        this.requiresNew = new TransactionTemplate(txm);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ---------------- 交接 ----------------

    /** 建采购单（供应链只落库，提交在供应链 worker 上异步做）；调用方事务内，幂等键 deliveryNo。 */
    PurchaseOrderView create(DeliveryOrderRow d, List<DeliveryItemRow> open) {
        PostalAddressDto a = s.decrypt(d.receiverSnapshot).address();
        String email = s.decrypt(d.receiverSnapshot).email();
        return purchaseOrders.createForDelivery(new PurchaseOrderApi.CreatePurchaseOrderCommand(
                d.deliveryNo,
                d.fulfillmentNo,
                d.orderNo,
                d.sellerId,
                d.warehouseId,
                open.stream()
                        .map(i -> new PurchaseOrderApi.Line(
                                i.itemId,
                                i.offerId,
                                FulfillmentStore.remaining(i).intValueExact()))
                        .toList(),
                shipTo(a, email),
                d.addressVersion,
                FulfillmentStore.instant(d.currentShipBy),
                biz(d)));
    }

    // ---------------- 取消 ----------------

    /** 拦截已交接的直发发货单（调用方事务内，供应链只登记取消请求，不在请求线程调供应商）。 */
    CancelDecision cancel(String requestNo, DeliveryOrderRow d, Map<Long, BigDecimal> lines) {
        CancelDecision decision = purchaseOrders
                .requestCancel(new PurchaseOrderApi.CancelCommand(
                        requestNo,
                        d.deliveryNo,
                        lines.entrySet().stream()
                                .map(e -> new PurchaseOrderApi.CancelLine(
                                        e.getKey(), e.getValue().intValueExact()))
                                .toList()))
                .decision();
        count("cancel", decision.name(), d);
        log.info(
                "dropship cancel requested: delivery={} po={} request={} decision={}",
                d.deliveryNo,
                d.supplierPoNo,
                requestNo,
                decision);
        return decision;
    }

    // ---------------- 改址 ----------------

    /**
     * 已交接的直发发货单改收件地址：供应链在请求线程同步调供应商（已提交且声明 ADDRESS_UPDATE_AFTER_SUBMIT 时），所以放在独立事务里、
     * 不持发货单行锁。给供应链的版本号取当前采购单版本 + 1（单调递增）：交易回滚改址时传的是更小的旧版本号，透传会被供应链拒绝，
     * 采购单就停在新地址上。返回 null 表示成功（含发货单没有采购单），否则为失败原因。
     */
    String updateShipTo(String changeNo, DeliveryOrderRow d, PostalAddressDto address) {
        String email = s.decrypt(d.receiverSnapshot).email();
        String reason = requiresNew.execute(t -> {
            Optional<PurchaseOrderView> current = current(d);
            if (current.isEmpty() || closedAtSupplier(current.get())) {
                return null; // 供应商侧没有活单（拒单 / 已取消）：只改发货单，重新交接与否由运营处理
            }
            AddressDecision decision = purchaseOrders
                    .updateShipTo(new PurchaseOrderApi.UpdateShipToCommand(
                            changeNo,
                            d.deliveryNo,
                            shipTo(address, email),
                            current.get().addressVersion() + 1))
                    .decision();
            return switch (decision) {
                case UPDATED, NOT_FOUND -> null;
                case REJECTED_SUBMITTED -> "SUPPLIER_SUBMITTED";
                case VERSION_MISMATCH -> "VERSION_MISMATCH";
            };
        });
        count("address", reason == null ? "UPDATED" : reason, d);
        log.info("dropship address change: delivery={} po={} result={}", d.deliveryNo, d.supplierPoNo, reason);
        return reason;
    }

    /** 现在改址能否生效（前台改址入口的可见性）：没有采购单视为可改。 */
    boolean addressUpdatable(DeliveryOrderRow d) {
        return current(d).map(v -> closedAtSupplier(v) || v.addressUpdatable()).orElse(true);
    }

    /** 供应商侧已没有活单（拒单或已取消）。 */
    static boolean closedAtSupplier(PurchaseOrderView v) {
        return "REJECTED".equals(v.status()) || "CANCELLED".equals(v.status());
    }

    /** 发货单当前的采购单（换源后为最新一张）。 */
    Optional<PurchaseOrderView> current(DeliveryOrderRow d) {
        return purchaseOrders.listByOrder(d.orderNo).stream()
                .filter(v -> d.deliveryNo.equals(v.deliveryNo()))
                .max(Comparator.comparingInt(PurchaseOrderView::routeSeq));
    }

    // ---------------- 公共 ----------------

    static ShipToDto shipTo(PostalAddressDto a, String email) {
        return new ShipToDto(
                a.name(),
                a.phone(),
                email,
                a.street1(),
                a.street2(),
                a.city(),
                a.state(),
                a.zip(),
                a.country() == null || a.country().isBlank() ? "US" : a.country());
    }

    static String biz(DeliveryOrderRow d) {
        return d.bizCode == null || d.bizCode.isBlank() ? dropshipBiz() : d.bizCode;
    }

    /** 指标 shop.fulfillment.dropship{step, outcome, biz}：step = handoff / cancel / address / ship / delay。 */
    void count(String step, String outcome, DeliveryOrderRow d) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter("shop.fulfillment.dropship", "step", step, "outcome", outcome, "biz", biz(d))
                    .increment();
        }
    }
}
