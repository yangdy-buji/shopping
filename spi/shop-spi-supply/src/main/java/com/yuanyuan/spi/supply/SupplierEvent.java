package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 供应商推送（或轮询转成）的标准事件（密封类型，11 种）。{@link #dedupKey()} 对同一报文里的同一事件必须稳定（平台据此去重），
 * {@link #occurredAt()} 是供应商侧发生时间（平台丢弃比已采纳的更早的库存、状态）。事件不带收件人信息。
 *
 * <p>平台模块里也有同名的领域事件（如供应链的 {@code SupplierStockChanged}），用 {@code SupplierEvent.StockChanged} 这样的限定名引用。
 */
public sealed interface SupplierEvent
        permits SupplierEvent.ProductChanged,
                SupplierEvent.VariantChanged,
                SupplierEvent.StockChanged,
                SupplierEvent.CostChanged,
                SupplierEvent.ProductDelisted,
                SupplierEvent.OrderStatusChanged,
                SupplierEvent.OrderSplit,
                SupplierEvent.ShipmentUpdated,
                SupplierEvent.ClaimUpdated,
                SupplierEvent.WalletChanged,
                SupplierEvent.Unrecognized {

    String dedupKey();

    Instant occurredAt();

    /** 商品资料变了（标题、图片、描述）；平台按需重新 {@link CatalogPort#getProduct}。 */
    record ProductChanged(String dedupKey, Instant occurredAt, String sourceProductId, Map<String, String> attributes)
            implements SupplierEvent {
        public ProductChanged {
            check(dedupKey, occurredAt);
            Models.text(sourceProductId, "sourceProductId");
            attributes = Models.attrs(attributes);
        }
    }

    /** 变体资料变了（规格、重量）。 */
    record VariantChanged(
            String dedupKey,
            Instant occurredAt,
            String sourceProductId,
            String sourceVariantId,
            Map<String, String> attributes)
            implements SupplierEvent {
        public VariantChanged {
            check(dedupKey, occurredAt);
            sourceProductId = Models.orEmpty(sourceProductId);
            Models.text(sourceVariantId, "sourceVariantId");
            attributes = Models.attrs(attributes);
        }
    }

    /** 库存变了。 */
    record StockChanged(String dedupKey, Instant occurredAt, List<StockLevel> levels) implements SupplierEvent {
        public StockChanged {
            check(dedupKey, occurredAt);
            levels = Models.nonEmpty(levels, "levels");
        }
    }

    /** 成本变了。 */
    record CostChanged(String dedupKey, Instant occurredAt, String sourceVariantId, Money newCost)
            implements SupplierEvent {
        public CostChanged {
            check(dedupKey, occurredAt);
            Models.text(sourceVariantId, "sourceVariantId");
            Models.required(newCost, "newCost");
        }
    }

    /** 商品（或其中若干变体）下架。 */
    record ProductDelisted(String dedupKey, Instant occurredAt, String sourceProductId, List<String> sourceVariantIds)
            implements SupplierEvent {
        public ProductDelisted {
            check(dedupKey, occurredAt);
            Models.text(sourceProductId, "sourceProductId");
            sourceVariantIds = Models.list(sourceVariantIds);
        }

        /** 整个商品下架（没有点名变体）。 */
        public boolean wholeProduct() {
            return sourceVariantIds.isEmpty();
        }
    }

    /** 供应商订单状态变了。 */
    record OrderStatusChanged(
            String dedupKey, Instant occurredAt, SupplierOrderRef ref, SupplierOrderStatus status, String rawStatus)
            implements SupplierEvent {
        public OrderStatusChanged {
            check(dedupKey, occurredAt);
            Models.required(ref, "ref");
            Models.required(status, "status");
            rawStatus = Models.orEmpty(rawStatus);
        }
    }

    /** 供应商把一个订单拆成了多个（{@link SupplierCapability#ORDER_MAY_SPLIT}）。 */
    record OrderSplit(String dedupKey, Instant occurredAt, SupplierOrderRef original, List<SupplierOrderRef> parts)
            implements SupplierEvent {
        public OrderSplit {
            check(dedupKey, occurredAt);
            Models.required(original, "original");
            parts = Models.nonEmpty(parts, "parts");
        }
    }

    /** 运单新增或更新（含运单号替换：{@link SupplierShipment#previousTrackingNo()}）。 */
    record ShipmentUpdated(String dedupKey, Instant occurredAt, SupplierOrderRef ref, SupplierShipment shipment)
            implements SupplierEvent {
        public ShipmentUpdated {
            check(dedupKey, occurredAt);
            Models.required(ref, "ref");
            Models.required(shipment, "shipment");
        }
    }

    /** 索赔状态变了。 */
    record ClaimUpdated(String dedupKey, Instant occurredAt, ClaimRef ref, ClaimStatus status, String rawStatus)
            implements SupplierEvent {
        public ClaimUpdated {
            check(dedupKey, occurredAt);
            Models.required(ref, "ref");
            Models.required(status, "status");
            rawStatus = Models.orEmpty(rawStatus);
        }
    }

    /** 预付余额变了。 */
    record WalletChanged(String dedupKey, Instant occurredAt, WalletBalance balance) implements SupplierEvent {
        public WalletChanged {
            check(dedupKey, occurredAt);
            Models.required(balance, "balance");
        }
    }

    /** 认不出的报文：平台开工单，原始报文在收件箱。 */
    record Unrecognized(String dedupKey, Instant occurredAt, String type, String summary) implements SupplierEvent {
        public Unrecognized {
            check(dedupKey, occurredAt);
            type = Models.orEmpty(type);
            summary = Models.orEmpty(summary);
        }
    }

    private static void check(String dedupKey, Instant occurredAt) {
        Models.text(dedupKey, "dedupKey");
        Models.required(occurredAt, "occurredAt");
    }
}
