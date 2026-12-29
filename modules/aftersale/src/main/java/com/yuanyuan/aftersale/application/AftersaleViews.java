package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.ActorType;
import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleGiftView;
import com.yuanyuan.aftersale.api.AftersaleItemView;
import com.yuanyuan.aftersale.api.AftersaleRefundStatus;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.LogView;
import com.yuanyuan.aftersale.api.RefundSplit;
import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.api.ReturnAddressView;
import com.yuanyuan.aftersale.api.ReturnLabelView;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy.Facts;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.EvidenceRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.LogRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.SplitRow;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.TradeInternalApi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 视图组装（买家视图不含内部备注与风控标记）；可执行动作统一由 {@link AftersaleActionPolicy} 计算。 */
@Component
class AftersaleViews {

    private final AftersaleStore store;
    private final ObjectProvider<ObjectStorage> storage;
    private final ObjectProvider<TradeInternalApi> trade;
    private final ObjectProvider<SellerFulfillmentApi> fulfillment;
    private final ObjectProvider<WarehouseAdminApi> warehouses;

    AftersaleViews(
            AftersaleStore store,
            ObjectProvider<ObjectStorage> storage,
            ObjectProvider<TradeInternalApi> trade,
            ObjectProvider<SellerFulfillmentApi> fulfillment,
            ObjectProvider<WarehouseAdminApi> warehouses) {
        this.store = store;
        this.storage = storage;
        this.trade = trade;
        this.fulfillment = fulfillment;
        this.warehouses = warehouses;
    }

    static Facts facts(Agg a) {
        return facts(a.o, a.shipment);
    }

    static Facts facts(OrderRow o, ReturnShipmentRow r) {
        return new Facts(
                AftersaleStatus.valueOf(o.status),
                o.subNode,
                AftersaleType.valueOf(o.type),
                o.returnMethod == null ? null : ReturnMethod.valueOf(o.returnMethod),
                o.refundStatus == null ? null : AftersaleRefundStatus.valueOf(o.refundStatus),
                r != null && r.labelUrl != null && !Boolean.TRUE.equals(r.labelVoided),
                r != null && r.inspectResult != null,
                Boolean.TRUE.equals(o.refundOnScan),
                Boolean.TRUE.equals(o.disputeHold));
    }

    static List<String> buyerActions(Agg a) {
        return AftersaleActionPolicy.buyer(facts(a));
    }

    static List<String> sellerActions(Agg a) {
        List<String> out = AftersaleActionPolicy.seller(facts(a));
        // 已完成服务的质量问题：可同意退款，也可安排免费重新上门（售后“增值服务”第 3 条）
        if (a.status() == AftersaleStatus.WAIT_SELLER_AUDIT
                && ServiceAftersale.QUALITY.equals(a.o.reasonCode)
                && ServiceWorkOrders.allService(a)) {
            out = new java.util.ArrayList<>(out);
            out.add(AftersaleActionPolicy.REDO_SERVICE);
        }
        return out;
    }

    AftersaleView buyerView(Agg a) {
        return new AftersaleView(a.no(), a.status(), AftersaleSupport.instant(a.o.nodeDeadlineAt), buyerActions(a));
    }

    AftersaleView sellerView(Agg a) {
        return new AftersaleView(a.no(), a.status(), AftersaleSupport.instant(a.o.nodeDeadlineAt), sellerActions(a));
    }

    AftersaleSummaryView summary(OrderRow o, boolean internal) {
        return summaries(List.of(o), internal).getFirst();
    }

    /**
     * 列表摘要：一页售后单的行、退货运单各查一次，商品图一次批量向交易取（全局 review，变更 iteration-5 #854；原先每行 2 次查库 + 1 次跨模块调用）。
     */
    List<AftersaleSummaryView> summaries(List<OrderRow> rows, boolean internal) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<String> nos = rows.stream().map(o -> o.aftersaleNo).toList();
        Map<String, List<ItemRow>> items = new HashMap<>();
        for (ItemRow i : store.lines.itemsOf(nos)) {
            items.computeIfAbsent(i.aftersaleNo, k -> new ArrayList<>()).add(i);
        }
        Map<String, ItemRow> firsts = new HashMap<>();
        items.forEach((no, list) -> firsts.put(no, firstItem(list)));
        // 买家列表（小程序审计 S2，cn-#58）：可执行动作与详情同一个判定；首图取下单时的商品图。后台视图不带，免得多查
        Map<String, ReturnShipmentRow> shipments = new HashMap<>();
        Map<Long, String> images = Map.of();
        if (!internal) {
            for (ReturnShipmentRow r : store.misc.shipmentsOf(nos)) {
                shipments.putIfAbsent(r.aftersaleNo, r);
            }
            images = images(firsts.values().stream()
                    .map(i -> i.itemId)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .toList());
        }
        List<AftersaleSummaryView> out = new ArrayList<>(rows.size());
        for (OrderRow o : rows) {
            out.add(summary(o, internal, firsts.get(o.aftersaleNo), shipments.get(o.aftersaleNo), images));
        }
        return out;
    }

    /** 首个商品行（没有商品行取第一行）。 */
    private static ItemRow firstItem(List<ItemRow> items) {
        return items.stream()
                .filter(i -> ItemType.GOODS.name().equals(i.itemType))
                .findFirst()
                .orElse(items.isEmpty() ? null : items.get(0));
    }

    private AftersaleSummaryView summary(
            OrderRow o, boolean internal, ItemRow first, ReturnShipmentRow shipment, Map<Long, String> images) {
        String title = first == null ? null : first.title;
        List<String> actions = internal ? List.of() : AftersaleActionPolicy.buyer(facts(o, shipment));
        String image = internal || first == null || first.itemId == null ? null : images.get(first.itemId);
        return new AftersaleSummaryView(
                o.aftersaleNo,
                o.orderNo,
                AftersaleType.valueOf(o.type),
                AftersaleStatus.valueOf(o.status),
                Initiator.valueOf(o.initiator),
                o.reasonCode,
                AftersaleSupport.moneyOrZero(o.applyAmount),
                AftersaleSupport.money(o.refundTotal),
                o.refundStatus == null ? null : AftersaleRefundStatus.valueOf(o.refundStatus),
                title,
                AftersaleSupport.instant(o.createdAt),
                AftersaleSupport.instant(o.nodeDeadlineAt),
                Boolean.TRUE.equals(o.policyIn),
                internal ? o.riskFlag : null,
                actions,
                image,
                o.sellerId == null ? 0 : o.sellerId);
    }

    /** 订单行下单时的商品图；交易模块不可用或查询失败时为空，不影响售后视图。 */
    Map<Long, String> images(List<Long> itemIds) {
        TradeInternalApi t = trade.getIfAvailable();
        if (t == null || itemIds.isEmpty()) {
            return Map.of();
        }
        try {
            return t.itemImages(itemIds);
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    AftersaleDetailView detail(Agg a, boolean internal) {
        OrderRow o = a.o;
        Map<Long, List<RefundSplit>> splits = new HashMap<>();
        for (SplitRow r : store.lines.splits(o.aftersaleNo)) {
            splits.computeIfAbsent(r.itemId, k -> new ArrayList<>())
                    .add(new RefundSplit(
                            r.itemId,
                            AmountComponent.valueOf(r.component),
                            r.sourceId,
                            r.bearer,
                            Money.of(r.amount, SiteContext.currency())));
        }
        Map<Long, String> images = internal
                ? Map.of()
                : images(a.items.stream()
                        .map(i -> i.itemId)
                        .filter(java.util.Objects::nonNull)
                        .toList());
        List<AftersaleItemView> items = a.items.stream()
                .map(i -> new AftersaleItemView(
                        i.itemId,
                        i.offerId,
                        i.title,
                        ItemType.valueOf(i.itemType),
                        i.parentItemId,
                        new Quantity(i.quantity),
                        Money.of(i.maxRefundable, SiteContext.currency()),
                        Money.of(i.applyAmount, SiteContext.currency()),
                        AftersaleSupport.money(i.approvedAmount),
                        AftersaleSupport.money(i.inspectedAmount),
                        splits.getOrDefault(i.itemId, List.of()),
                        images.get(i.itemId)))
                .toList();
        List<AftersaleGiftView> gifts =
                a.gifts.stream().map(AftersaleViews::gift).toList();
        ReturnShipmentView shipment = a.shipment == null ? null : shipment(a.shipment);
        return new AftersaleDetailView(
                summary(o, internal),
                o.systemTrigger == null ? null : SystemTrigger.valueOf(o.systemTrigger),
                Responsibility.valueOf(o.responsibility),
                o.description,
                items,
                gifts,
                AftersaleSupport.moneyOrZero(o.refundFreightAmount),
                AftersaleSupport.moneyOrZero(o.sellerBorneFreight),
                AftersaleSupport.moneyOrZero(o.returnLabelFee),
                AftersaleSupport.moneyOrZero(o.giftDeductionAmount),
                o.refundNo,
                o.linkedAftersaleNo,
                o.caseNo,
                shipment,
                timeline(o.aftersaleNo, internal),
                internal ? sellerActions(a) : buyerActions(a),
                showsReturnAddress(o) ? returnAddress(o.sellerId, o.returnWarehouseId) : null);
    }

    /** 自寄退货、等待寄回或寄回途中、已定退货仓（小程序审计 S3，cn-#60）。 */
    static boolean showsReturnAddress(OrderRow o) {
        return ReturnMethod.BUYER_SELF.name().equals(o.returnMethod)
                && o.returnWarehouseId != null
                && o.sellerId != null
                && (AftersaleStatus.WAIT_BUYER_RETURN.name().equals(o.status)
                        || AftersaleStatus.WAIT_SELLER_RECEIVE.name().equals(o.status));
    }

    /**
     * 退货收件地址：仓库登记的发货地址，没登记时用仓库地址（无联系人与电话）；都取不到为空，不影响详情。
     * 先用不抛异常的仓库列表确认仓库属于该商家，再查发货地址：getShipFrom 对非本商家仓库抛业务异常，
     * 在详情的只读事务里会把整个事务标成只能回滚。
     */
    ReturnAddressView returnAddress(long sellerId, long warehouseId) {
        WarehouseAdminApi w = warehouses.getIfAvailable();
        if (w == null) {
            return null;
        }
        Optional<WarehouseView> wh;
        try {
            wh = w.listWarehouses(sellerId).stream()
                    .filter(v -> v.id() == warehouseId)
                    .findFirst();
        } catch (RuntimeException e) {
            return null;
        }
        if (wh.isEmpty()) {
            return null;
        }
        SellerFulfillmentApi f = fulfillment.getIfAvailable();
        Optional<ShipFromDto> from = f == null ? Optional.empty() : f.getShipFrom(sellerId, warehouseId);
        if (from.isPresent()) {
            ShipFromDto a = from.get();
            String name = a.name() != null && !a.name().isBlank() ? a.name() : a.company();
            return new ReturnAddressView(
                    name,
                    a.phone(),
                    a.country(),
                    a.state(),
                    a.city(),
                    a.district(),
                    a.regionCode(),
                    a.street1(),
                    a.street2(),
                    a.zip());
        }
        WarehouseView v = wh.get();
        if (v.address() == null) {
            return null;
        }
        return new ReturnAddressView(
                v.name(),
                null,
                v.address().country(),
                v.address().state(),
                v.address().city(),
                v.address().district(),
                v.address().regionCode(),
                v.address().line1(),
                v.address().line2(),
                v.address().postalCode());
    }

    static AftersaleGiftView gift(GiftRow g) {
        return new AftersaleGiftView(
                g.giftItemId,
                g.offerId,
                g.title,
                new Quantity(g.quantity),
                Money.of(g.deductValue, SiteContext.currency()),
                GiftHandling.valueOf(g.handling),
                GiftResult.valueOf(g.result));
    }

    static ReturnShipmentView shipment(ReturnShipmentRow r) {
        boolean voided = Boolean.TRUE.equals(r.labelVoided);
        return new ReturnShipmentView(
                ReturnMethod.valueOf(r.method),
                r.carrierCode,
                r.trackingNo,
                voided ? null : printable(r.labelUrl),
                voided ? null : r.qrCodeUrl,
                AftersaleSupport.money(r.labelFee),
                AftersaleSupport.instant(r.shipBy),
                AftersaleSupport.instant(r.shippedAt),
                AftersaleSupport.instant(r.signedAt),
                r.inspectResult == null ? null : InspectResult.valueOf(r.inspectResult),
                r.inspectRemark,
                labelIssue(r),
                r.trackException);
    }

    /** 面单问题（变更 iteration-5 #711）：已有面单、已作废或已改自寄时为空。 */
    static String labelIssue(ReturnShipmentRow r) {
        if (r.labelUrl != null
                || Boolean.TRUE.equals(r.labelVoided)
                || ReturnMethod.BUYER_SELF.name().equals(r.method)) {
            return null;
        }
        if (r.labelFailedAt != null) {
            return ReturnShipmentView.LABEL_FAILED;
        }
        return r.labelRetryAt != null ? ReturnShipmentView.LABEL_RETRYING : null;
    }

    static ReturnLabelView label(ReturnShipmentRow r) {
        if (r == null || r.labelUrl == null || Boolean.TRUE.equals(r.labelVoided)) {
            return null;
        }
        return new ReturnLabelView(
                r.carrierCode,
                r.trackingNo,
                printable(r.labelUrl),
                r.qrCodeUrl,
                AftersaleSupport.money(r.labelFee),
                AftersaleSupport.instant(r.labelExpiresAt));
    }

    /**
     * 给买家 / 后台的面单下载地址：只给 http(s) 链接。中国站快递鸟的退货件由快递员上门取件、现场打单（cn-#34），
     * 面单引用不是可下载地址，只展示运单号；内部仍以 label_url 非空表示已有面单。
     */
    static String printable(String labelUrl) {
        return labelUrl != null && (labelUrl.startsWith("https://") || labelUrl.startsWith("http://"))
                ? labelUrl
                : null;
    }

    List<LogView> timeline(String no, boolean internal) {
        Map<Long, List<String>> evidence = new HashMap<>();
        ObjectStorage st = storage.getIfAvailable();
        for (EvidenceRow e : store.misc.evidence(no)) {
            String url = e.logId == null ? null : evidenceUrl(st, e.fileKey);
            if (url != null) {
                evidence.computeIfAbsent(e.logId, k -> new ArrayList<>()).add(url);
            }
        }
        List<LogView> out = new ArrayList<>();
        for (LogRow r : store.misc.logs(no)) {
            if (!internal && !Boolean.TRUE.equals(r.visibleToBuyer)) {
                continue;
            }
            ActorType actor = ActorType.valueOf(r.actorType);
            AftersaleAction action = AftersaleAction.valueOf(r.action);
            out.add(new LogView(
                    actor,
                    action,
                    // 买家视图只保留写给买家的正文（变更 iteration-5 #740）
                    internal || com.yuanyuan.aftersale.domain.BuyerVisibility.showContent(actor, action)
                            ? r.content
                            : null,
                    AftersaleSupport.money(r.proposedAmount),
                    evidence.getOrDefault(r.id, List.of()),
                    AftersaleSupport.instant(r.createdAt)));
        }
        return out;
    }

    /** 凭证有效期：短时签名 GET（迭代 4 #121，上限 ObjectStorage.MAX_GET_TTL）。 */
    static final java.time.Duration EVIDENCE_URL_TTL = java.time.Duration.ofMinutes(10);

    /**
     * 售后凭证的展示地址：私有对象的短时签名 GET（调用方已按售后单归属 / 后台权限做过访问控制）。
     * 只为本模块签发的 aftersale/ 前缀签名——S-03 修复前库里可能存有买家提交的任意键，签任意键等于越权读任意对象；其他键不展示。
     * 未配置对象存储时（本地测试）原样返回文件键。
     */
    static String evidenceUrl(ObjectStorage st, String fileKey) {
        if (fileKey == null || !fileKey.startsWith(EVIDENCE_PREFIX) || fileKey.contains("..")) {
            return null;
        }
        return st == null ? fileKey : st.presignGet(fileKey, EVIDENCE_URL_TTL).url();
    }

    static final String EVIDENCE_PREFIX = "aftersale/";
}
