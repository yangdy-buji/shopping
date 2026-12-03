package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.PaymentShippingApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 小程序发货信息上传的编排（中国站 C3-3d，变更 cn-#36；设计 23 页 §5.6 第 6 条）：子单全部发货（OrderShipped allShipped）后，若父单下全部实物子单的
 * 正常发货单都已发出，把各子单带运单号的正向包裹交给支付登记上传（{@link PaymentShippingApi}，按支付尝试幂等，并发的子单各登记一次也只上传一次）。
 *
 * <ul>
 *   <li>只在中国站；是否需要上传（小程序内微信支付）由支付判定，其余返回 NOT_APPLICABLE
 *   <li>不参与首次上传：补发（RESHIP）发货单、退货包裹；首次上传之后才有的包裹不重传（微信每笔支付只有一次修改与一次重新发货机会，第二轮处理）
 *   <li>没有带运单号的包裹（自提、虚拟商品）暂不上传，记日志（随 C4-2 自提文案一起做）
 *   <li>顺丰要收件人联系方式：收货人手机号按 {@link PiiMasker#maskCnMobile} 掩码后传；包裹多于 15 个只传前 15 个
 * </ul>
 * 监听器不向外抛异常（登记失败只记日志，不让事件重投与支付的重试叠加）。
 */
@Component
class WechatShippingListener {

    private static final Logger log = LoggerFactory.getLogger(WechatShippingListener.class);
    static final int MAX_PACKAGES = 15;
    private static final Set<DeliveryStatus> SENT = Set.of(DeliveryStatus.SHIPPED, DeliveryStatus.DELIVERED);
    private static final Set<DeliveryStatus> DROPPED = Set.of(DeliveryStatus.CANCELLED, DeliveryStatus.INTERCEPTED);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final FulfillmentApi fulfillment;
    private final PaymentShippingApi shipping;

    WechatShippingListener(
            ConsumedEventGuard guard, OrderLines orders, FulfillmentApi fulfillment, PaymentShippingApi shipping) {
        this.guard = guard;
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.shipping = shipping;
    }

    @ApplicationModuleListener
    void on(OrderShipped e) {
        if (!SiteContext.chinaSite() || !e.allShipped() || e.parentOrderNo() == null) {
            return;
        }
        if (!guard.firstTime(e.eventId(), "trade.wechatShippingInfo")) {
            return;
        }
        try {
            request(e.parentOrderNo());
        } catch (RuntimeException ex) {
            log.warn("wechat shipping info request failed: parent={}, {}", e.parentOrderNo(), ex.toString());
        }
    }

    void request(String parentOrderNo) {
        List<TradeOrderRow> physical = orders.ordersOf(parentOrderNo).stream()
                .filter(o -> FulfillmentType.orPhysical(o.fulfillmentType) == FulfillmentType.PHYSICAL)
                .filter(o -> !OrderStatus.CLOSED.name().equals(o.status))
                .toList();
        if (physical.isEmpty()) {
            return;
        }
        List<PaymentShippingApi.ShippingPackage> packages = new ArrayList<>();
        for (TradeOrderRow o : physical) {
            List<FulfillmentApi.DeliveryView> normal = fulfillment.listDeliveries(o.orderNo).stream()
                    .filter(d -> !"RESHIP".equals(d.deliveryType()))
                    .filter(d -> !DROPPED.contains(d.status()))
                    .toList();
            if (normal.isEmpty() || !normal.stream().allMatch(d -> SENT.contains(d.status()))) {
                return; // 还有子单没发完，等它的 OrderShipped
            }
            Set<String> deliveryNos =
                    normal.stream().map(FulfillmentApi.DeliveryView::deliveryNo).collect(Collectors.toSet());
            Map<Long, OrderItemRow> items = orders.itemsOf(o.orderNo).stream()
                    .collect(Collectors.toMap(i -> i.itemId, Function.identity(), (a, b) -> a));
            String contact = contact(o);
            for (FulfillmentApi.PackageView p : fulfillment.listPackages(o.orderNo)) {
                if (p.direction() != Direction.OUTBOUND
                        || !deliveryNos.contains(p.bizNo())
                        || p.trackingNo() == null
                        || p.trackingNo().isBlank()) {
                    continue;
                }
                packages.add(new PaymentShippingApi.ShippingPackage(
                        p.trackingNo(), p.carrierCode(), describe(p, items), contact));
            }
        }
        if (packages.isEmpty()) {
            log.info("wechat shipping info skipped, no tracked package: parent={}", parentOrderNo);
            return;
        }
        if (packages.size() > MAX_PACKAGES) {
            log.warn(
                    "wechat shipping info: {} packages, only the first {} are sent: parent={}",
                    packages.size(),
                    MAX_PACKAGES,
                    parentOrderNo);
            packages = packages.subList(0, MAX_PACKAGES);
        }
        PaymentShippingApi.RequestOutcome r = shipping.requestShippingUpload(
                new PaymentShippingApi.ShippingUploadRequest(parentOrderNo, "EXPRESS", packages));
        log.info("wechat shipping info {}: parent={}, packages={}", r, parentOrderNo, packages.size());
    }

    private static String contact(TradeOrderRow o) {
        try {
            ReceiverSnapshot r =
                    com.yuanyuan.trade.infrastructure.TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
            return r == null ? null : PiiMasker.maskCnMobile(r.phone());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 商品描述：标题*数量，多行用「；」连接（接入包截到 120 字）。 */
    static String describe(FulfillmentApi.PackageView p, Map<Long, OrderItemRow> items) {
        String s = p.items().stream()
                .map(i -> {
                    OrderItemRow row = items.get(i.itemId());
                    String title = row == null || row.title == null ? "" : row.title.trim();
                    return title.isEmpty()
                            ? null
                            : title + "*"
                                    + i.quantity().value().stripTrailingZeros().toPlainString();
                })
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.joining("；"));
        return s.isEmpty() ? null : s;
    }
}
