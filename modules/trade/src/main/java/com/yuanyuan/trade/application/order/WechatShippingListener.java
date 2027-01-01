package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.PaymentShippingApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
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
 *   <li>门店自提（cn-#144）：交货后按用户自提（logistics_type 4）登记一次，只带商品描述；一期只有一个卖家，父单里实物子单要么全自提、要么全快递，混合时记告警并只按快递登记
 *   <li>其他没有运单号的实物包裹不上传，记日志
 *   <li>纯虚拟父单（未关闭的子单都是服务券 / 数字凭证）：虚拟子单交付完成（FulfillmentSucceeded）后，若每个未关闭的虚拟子单都已发券 / 发放，
 *       按虚拟发货（logistics_type 3，不带运单号与快递公司，只有商品描述）登记一次；父单里还有未关闭的实物子单时仍按快递走上面的实物路径（cn-#67）
 *   <li>已付款子单关单（OrderClosed wasPaid，未发货取消、整单拦截等）后按剩余子单补登记：别的子单可能早已发完，不会再有 OrderShipped / FulfillmentSucceeded。
 *       剩余实物子单须都已到已发货或已完成，没有剩余实物子单时按虚拟发货判定（cn-#120）
 *   <li>顺丰要收件人联系方式：收货人手机号按 {@link PiiMasker#maskCnMobile} 掩码后传；包裹多于 15 个只传 15 个，各子单轮流取（合单支付时每笔子单都要有包裹，#1072）
 * </ul>
 * 监听器不向外抛异常（登记失败只记日志，不让事件重投与支付的重试叠加）。
 */
@Component
class WechatShippingListener {

    private static final Logger log = LoggerFactory.getLogger(WechatShippingListener.class);
    static final int MAX_PACKAGES = 15;
    private static final Set<DeliveryStatus> SENT = Set.of(DeliveryStatus.SHIPPED, DeliveryStatus.DELIVERED);
    private static final Set<FulfillmentType> VIRTUAL = Set.of(FulfillmentType.VOUCHER, FulfillmentType.CREDENTIAL);
    private static final Set<String> SHIPPED = Set.of(OrderStatus.SHIPPED.name(), OrderStatus.COMPLETED.name());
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

    @ApplicationModuleListener
    void on(FulfillmentSucceeded e) {
        if (!SiteContext.chinaSite() || e.parentOrderNo() == null || !VIRTUAL.contains(e.type())) {
            return;
        }
        if (!guard.firstTime(e.eventId(), "trade.wechatShippingInfo.virtual")) {
            return;
        }
        try {
            requestVirtual(e.parentOrderNo());
        } catch (RuntimeException ex) {
            log.warn("wechat virtual shipping info request failed: parent={}, {}", e.parentOrderNo(), ex.toString());
        }
    }

    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (!SiteContext.chinaSite() || !e.wasPaid() || e.parentOrderNo() == null) {
            return;
        }
        if (!guard.firstTime(e.eventId(), "trade.wechatShippingInfo.closed")) {
            return;
        }
        try {
            requestAfterClose(e.parentOrderNo());
        } catch (RuntimeException ex) {
            log.warn(
                    "wechat shipping info request after close failed: parent={}, {}", e.parentOrderNo(), ex.toString());
        }
    }

    /**
     * 子单关闭后按剩余子单补登记。剩余实物子单以交易状态已发货为准（部分包裹先发出的子单仍是待发货，发完时由它自己的 OrderShipped 登记），
     * 之后与正常发货走同一套判定；已登记过的父单由支付按支付尝试幂等。
     */
    void requestAfterClose(String parentOrderNo) {
        List<TradeOrderRow> physical = openPhysical(parentOrderNo);
        if (physical.isEmpty()) {
            requestVirtual(parentOrderNo);
        } else if (physical.stream().allMatch(o -> SHIPPED.contains(o.status))) {
            request(parentOrderNo);
        }
    }

    /**
     * 纯虚拟父单的虚拟发货登记。交付事实以履约为准（{@link FulfillmentApi#virtualState}，履约在发事件前已提交），并发交付的两个虚拟子单至少后处理的一方
     * 能看到全部已发放；重复登记由支付按支付尝试幂等。
     */
    void requestVirtual(String parentOrderNo) {
        List<TradeOrderRow> open = orders.ordersOf(parentOrderNo).stream()
                .filter(o -> !OrderStatus.CLOSED.name().equals(o.status))
                .toList();
        if (open.isEmpty()
                || open.stream().anyMatch(o -> !VIRTUAL.contains(FulfillmentType.orPhysical(o.fulfillmentType)))) {
            return; // 有实物子单：按快递在 OrderShipped 时上传
        }
        List<GoodsText.Line> lines = new ArrayList<>();
        for (TradeOrderRow o : open) {
            FulfillmentApi.VirtualOrderState st = fulfillment.virtualState(o.orderNo);
            if (st == null || !st.issued()) {
                return; // 还有虚拟子单没发完，等它的 FulfillmentSucceeded
            }
            for (OrderItemRow i : orders.itemsOf(o.orderNo)) {
                GoodsText.add(lines, i, i.quantity, "*");
            }
        }
        String desc = GoodsText.join(lines);
        PaymentShippingApi.RequestOutcome r =
                shipping.requestShippingUpload(new PaymentShippingApi.ShippingUploadRequest(
                        parentOrderNo,
                        "VIRTUAL",
                        List.of(new PaymentShippingApi.ShippingPackage(null, null, desc, null))));
        log.info("wechat virtual shipping info {}: parent={}", r, parentOrderNo);
    }

    void request(String parentOrderNo) {
        List<TradeOrderRow> physical = openPhysical(parentOrderNo);
        if (physical.isEmpty()) {
            return;
        }
        List<PaymentShippingApi.ShippingPackage> packages = new ArrayList<>();
        List<GoodsText.Line> collected = new ArrayList<>();
        boolean sameCity = false;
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
            boolean instant = "INSTANT".equals(o.shipMode); // 骑手配送没有快递单号，按同城配送上传（cn-#170）
            if (instant || OrderViews.pickup(o)) {
                sameCity |= instant;
                items.values().forEach(i -> GoodsText.add(collected, i, i.quantity, "*"));
                continue;
            }
            String contact = contact(o);
            for (FulfillmentApi.PackageView p : fulfillment.listPackages(o.orderNo)) {
                if (p.direction() != Direction.OUTBOUND
                        || !deliveryNos.contains(p.bizNo())
                        || p.trackingNo() == null
                        || p.trackingNo().isBlank()) {
                    continue;
                }
                packages.add(new PaymentShippingApi.ShippingPackage(
                        p.trackingNo(), p.carrierCode(), describe(p, items), contact, o.orderNo));
            }
        }
        if (packages.isEmpty() && !collected.isEmpty()) {
            PaymentShippingApi.RequestOutcome r =
                    shipping.requestShippingUpload(new PaymentShippingApi.ShippingUploadRequest(
                            parentOrderNo,
                            sameCity ? "SAME_CITY" : "PICKUP",
                            List.of(new PaymentShippingApi.ShippingPackage(
                                    null, null, GoodsText.join(collected), null))));
            log.info("wechat {} shipping info {}: parent={}", sameCity ? "same-city" : "pickup", r, parentOrderNo);
            return;
        }
        if (!collected.isEmpty()) {
            log.warn("wechat shipping info: pickup and express mixed, only express is sent: parent={}", parentOrderNo);
        }
        if (packages.isEmpty()) {
            log.info("wechat shipping info skipped, no tracked package: parent={}", parentOrderNo);
            return;
        }
        if (packages.size() > MAX_PACKAGES) {
            log.warn(
                    "wechat shipping info: {} packages, only {} are sent: parent={}",
                    packages.size(),
                    MAX_PACKAGES,
                    parentOrderNo);
            packages = limit(packages);
        }
        PaymentShippingApi.RequestOutcome r = shipping.requestShippingUpload(
                new PaymentShippingApi.ShippingUploadRequest(parentOrderNo, "EXPRESS", packages));
        log.info("wechat shipping info {}: parent={}, packages={}", r, parentOrderNo, packages.size());
    }

    /** 只留 15 个；各子单轮流取，合单支付时每个商家的子单都要有包裹。 */
    static List<PaymentShippingApi.ShippingPackage> limit(List<PaymentShippingApi.ShippingPackage> packages) {
        Map<String, Integer> seen = new HashMap<>();
        Map<PaymentShippingApi.ShippingPackage, Integer> round = new IdentityHashMap<>();
        packages.forEach(p -> round.put(p, seen.merge(p.orderNo(), 1, Integer::sum)));
        return packages.stream()
                .sorted(Comparator.comparing(round::get))
                .limit(MAX_PACKAGES)
                .toList();
    }

    /** 父单下未关闭的实物子单。 */
    private List<TradeOrderRow> openPhysical(String parentOrderNo) {
        return orders.ordersOf(parentOrderNo).stream()
                .filter(o -> FulfillmentType.orPhysical(o.fulfillmentType) == FulfillmentType.PHYSICAL)
                .filter(o -> !OrderStatus.CLOSED.name().equals(o.status))
                .toList();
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

    /** 包裹的商品描述：标题 规格*数量，口径见 {@link GoodsText}。 */
    static String describe(FulfillmentApi.PackageView p, Map<Long, OrderItemRow> items) {
        List<GoodsText.Line> lines = new ArrayList<>();
        p.items()
                .forEach(i ->
                        GoodsText.add(lines, items.get(i.itemId()), i.quantity().value(), "*"));
        return GoodsText.join(lines);
    }
}
