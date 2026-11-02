package com.yuanyuan.web.admin.cs;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.cs.api.CsSidebarApi.SidebarContextView;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCaseItem;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsCompensationItem;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsMoney;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebar;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebarAftersale;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebarOrder;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebarPackage;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsTimelineItem;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 客服侧栏聚合（设计 §3.1“侧栏数据由 web-admin 聚合并脱敏”；变更 iteration-3 #19）：cs 只给工单上下文与关联键，订单（交易 OpsOrderApi.detail）、
 * 物流（履约 listPackages）、售后（AftersaleQueryApi.listByOrder）、赔付（cs listCompensations）由这里只读聚合。个人信息一律脱敏：
 * 收货人姓名与电话掩码、街道不返回、邮编只留前 3 位，买家邮箱掩码；工作台与外部工具侧栏同一份（外部工具不能看明文）。
 * 某个分区取数失败（模块不可用或契约尚未实现）只把分区名放进 unavailable，不影响其他分区。
 */
@Component
class CsSidebarAssembler {

    static final int MAX_ORDERS = 5;
    private static final Logger log = LoggerFactory.getLogger(CsSidebarAssembler.class);

    private final OpsOrderApi orders;
    private final FulfillmentApi fulfillment;
    private final AftersaleQueryApi aftersales;
    private final OpsCaseApi cases;
    private final BuyerApi buyers;

    CsSidebarAssembler(
            OpsOrderApi orders,
            FulfillmentApi fulfillment,
            AftersaleQueryApi aftersales,
            OpsCaseApi cases,
            BuyerApi buyers) {
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.aftersales = aftersales;
        this.cases = cases;
        this.buyers = buyers;
    }

    CsSidebar assemble(SidebarContextView ctx) {
        Set<String> unavailable = new LinkedHashSet<>();
        String email = null;
        if (ctx.buyerId() != null) {
            BuyerApi.BuyerView b = section("BUYER", unavailable, () -> buyers.getBuyer(ctx.buyerId()));
            email = b == null || b.email() == null ? null : PiiMasker.maskEmail(b.email());
        }
        List<String> orderNos = new ArrayList<>(ctx.recentOrderNos() == null ? List.of() : ctx.recentOrderNos());
        if (ctx.orderNo() != null && !orderNos.contains(ctx.orderNo())) {
            orderNos.addFirst(ctx.orderNo());
        }
        List<CsSidebarOrder> orderViews = new ArrayList<>();
        List<CsSidebarAftersale> aftersaleViews = new ArrayList<>();
        Set<String> seenAftersales = new LinkedHashSet<>();
        for (String no : orderNos.subList(0, Math.min(MAX_ORDERS, orderNos.size()))) {
            OrderDetailView d = section("ORDERS", unavailable, () -> orders.detail(no));
            if (d == null) {
                continue;
            }
            List<FulfillmentApi.PackageView> pkgs =
                    section("PACKAGES", unavailable, () -> fulfillment.listPackages(no));
            orderViews.add(order(d, pkgs == null ? List.of() : pkgs));
            List<AftersaleSummaryView> as = section("AFTERSALES", unavailable, () -> aftersales.listByOrder(no));
            if (as != null) {
                for (AftersaleSummaryView a : as) {
                    if (seenAftersales.add(a.aftersaleNo())) {
                        aftersaleViews.add(aftersale(a));
                    }
                }
            }
        }
        if (ctx.aftersaleNo() != null && !seenAftersales.contains(ctx.aftersaleNo())) {
            var found = section("AFTERSALES", unavailable, () -> aftersales.find(ctx.aftersaleNo()));
            if (found != null) {
                found.ifPresent(a -> aftersaleViews.add(aftersale(a)));
            }
        }
        List<CsCompensationItem> comps = List.of();
        if (ctx.buyerId() != null) {
            var page = section(
                    "COMPENSATIONS",
                    unavailable,
                    () -> cases.listCompensations(new OpsCaseApi.CompensationQuery(
                            null, null, null, ctx.buyerId(), null, null, null, new PageQuery(1, 10))));
            if (page != null) {
                comps = page.items().stream().map(CsCompensationItem::of).toList();
            }
        }
        return new CsSidebar(
                ctx.caseSummary() == null ? null : CsCaseItem.of(ctx.caseSummary()),
                ctx.buyerId() == null ? null : String.valueOf(ctx.buyerId()),
                email,
                ctx.orderNo(),
                ctx.aftersaleNo(),
                orderViews,
                aftersaleViews,
                comps,
                ctx.recentEvents() == null
                        ? List.of()
                        : ctx.recentEvents().stream().map(CsTimelineItem::of).toList(),
                List.copyOf(unavailable));
    }

    private static <T> T section(String name, Set<String> unavailable, Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            unavailable.add(name);
            log.info(
                    "cs sidebar section unavailable: section={} error={}",
                    name,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    static CsSidebarOrder order(OrderDetailView d, List<FulfillmentApi.PackageView> pkgs) {
        ReceiverSnapshot r = d.receiver();
        return new CsSidebarOrder(
                d.orderNo(),
                d.parentOrderNo(),
                d.status() == null ? null : d.status().name(),
                d.statusText(),
                d.price() == null ? null : CsMoney.of(d.price().payAmount()),
                d.createdAt(),
                d.paidAt(),
                r == null ? null : PiiMasker.maskName(r.name()),
                r == null ? null : PiiMasker.maskPhone(r.phone()),
                r == null ? null : r.state(),
                r == null ? null : zip3(r.zip()),
                d.lines() == null
                        ? List.of()
                        : d.lines().stream().map(l -> l.title()).toList(),
                pkgs.stream().map(CsSidebarAssembler::pkg).toList());
    }

    static CsSidebarPackage pkg(FulfillmentApi.PackageView p) {
        return new CsSidebarPackage(
                p.packageNo(),
                p.direction() == null ? null : p.direction().name(),
                p.carrierCode(),
                p.trackingNo(),
                p.status() == null ? null : p.status().name(),
                p.trackStatus() == null ? null : p.trackStatus().name(),
                p.latestEvent(),
                p.outboundAt(),
                p.deliveredAt(),
                zip3(p.deliveredZip()),
                p.signatureObtained(),
                p.deliveryPhotoAvailable());
    }

    static CsSidebarAftersale aftersale(AftersaleSummaryView a) {
        return new CsSidebarAftersale(
                a.aftersaleNo(),
                a.orderNo(),
                a.type() == null ? null : a.type().name(),
                a.status() == null ? null : a.status().name(),
                a.reasonCode(),
                CsMoney.of(a.applyAmount()),
                CsMoney.of(a.refundTotal()),
                a.refundStatus() == null ? null : a.refundStatus().name(),
                a.firstItemTitle(),
                a.createdAt(),
                a.nodeDeadlineAt());
    }

    static String zip3(String zip) {
        if (zip == null || zip.isBlank()) {
            return null;
        }
        return zip.length() < 3 ? "***" : zip.substring(0, 3) + "**";
    }
}
