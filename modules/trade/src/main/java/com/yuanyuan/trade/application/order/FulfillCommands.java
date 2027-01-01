package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交易 → 履约的建单命令与收件地址（变更 iteration-3 #10、#11）：收件信息、行、重量与危险品等级都取自下单快照，履约不回查交易。
 * 含明文个人信息的对象只在进程内传递，不写日志（record 的 toString 已掩码）。
 */
final class FulfillCommands {

    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private FulfillCommands() {}

    static FulfillmentApi.FulfillCommand of(
            ParentOrderRow p,
            TradeOrderRow o,
            List<OrderItemRow> items,
            Instant paidAt,
            Map<String, com.yuanyuan.config.api.ExtDefinitionView> defs) {
        ReceiverSnapshot r = TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
        List<FulfillmentApi.FulfillmentLineDto> lines = items.stream()
                .map(i -> {
                    OrderSnapshots.OfferSnapshot os =
                            TradeJson.read(i.offerSnapshot, OrderSnapshots.OfferSnapshot.class);
                    return new FulfillmentApi.FulfillmentLineDto(
                            i.itemId,
                            i.offerId,
                            i.productId,
                            i.itemType,
                            i.parentItemId,
                            i.title,
                            new Quantity(i.quantity),
                            Money.of(i.payAmount, SiteContext.currency()),
                            os == null ? null : os.weightLb(),
                            os == null ? null : os.hazmatClass(),
                            // 传到履约环节的标签与属性（propagate 含 FULFILLMENT），生成作业指引
                            com.yuanyuan.trade.domain.LineAttrs.forStage(
                                    defs,
                                    TradeJson.readStringMap(i.tags),
                                    TradeJson.readStringMap(i.extAttrs),
                                    com.yuanyuan.trade.domain.LineAttrs.FULFILLMENT),
                            os == null ? null : os.fulfillmentConfig(),
                            service(i, os));
                })
                .toList();
        Map<String, String> ext = new LinkedHashMap<>(TradeJson.readStringMap(p.extAttrs));
        ext.putAll(TradeJson.readStringMap(o.extAttrs));
        if (ExtAudience.isTest(TradeJson.readStringMap(p.tags))) {
            ext.put(ExtAudience.TEST, ""); // 履约据此先暂停发货，等运营放行（变更 iteration-5 #1056）
        }
        return new FulfillmentApi.FulfillCommand(
                o.orderNo,
                o.parentOrderNo,
                0,
                o.sellerId,
                o.userId,
                o.fulfillmentType,
                DeliveryBy.orPlatform(o.deliveryBy),
                lines,
                r == null ? null : r.email(),
                r == null ? null : r.phone(),
                address(r),
                o.addressVersion == null ? 1 : o.addressVersion,
                paidAt,
                o.promisedShipBy == null ? null : o.promisedShipBy.toInstant(ZoneOffset.UTC),
                endOfDay(o.promisedDeliveryTo),
                ext,
                // 子单业务身份（平台 SPI A5）：取订单行而不是 OrderPaid.bizCode——A3 之前登记的 OrderPaid 重投时为空串，行上已回填
                o.bizCode,
                o.pickupStoreId == null ? null : new FulfillmentApi.PickupInfo(o.pickupStoreId, o.pickupStoreName),
                instant(o));
    }

    private static FulfillmentApi.InstantInfo instant(TradeOrderRow o) {
        OrderSnapshots.InstantDelivery i = o.instantSnapshot == null
                ? null
                : TradeJson.read(o.instantSnapshot, OrderSnapshots.InstantDelivery.class);
        return i == null
                ? null
                : new FulfillmentApi.InstantInfo(i.storeId(), i.storeName(), i.distanceMeters(), i.readyAt());
    }

    /** 服务行的下单快照：服务类型、所需资质与占用号（履约不回查商品与订单）。 */
    private static FulfillmentApi.ServiceLineDto service(OrderItemRow i, OrderSnapshots.OfferSnapshot os) {
        if (!"SERVICE".equals(i.itemType) || os == null || os.serviceType() == null) {
            return null;
        }
        OrderSnapshots.ServiceAppointment a = i.serviceAppointment == null
                ? null
                : TradeJson.read(i.serviceAppointment, OrderSnapshots.ServiceAppointment.class);
        return new FulfillmentApi.ServiceLineDto(
                os.serviceType(), os.requiredLicenses(), a == null ? null : a.holdNo());
    }

    static FulfillmentApi.PostalAddressDto address(ReceiverSnapshot r) {
        if (r == null) {
            return null;
        }
        return new FulfillmentApi.PostalAddressDto(
                r.name(),
                null,
                r.line1(),
                r.line2(),
                r.city(),
                r.state(),
                r.zip(),
                r.country(),
                r.phone(),
                r.district(),
                r.regionCode(),
                r.longitude(),
                r.latitude());
    }

    /** 站点业务日 d 的日末（23:59:59.999，存 UTC）。 */
    static Instant endOfDay(LocalDate d) {
        return d == null
                ? null
                : d.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant().minusMillis(1);
    }
}
