package com.yuanyuan.web.buyer.site;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.user.api.PrivacyRequestApi;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 访问 / 导出请求的数据下载（隐私与合规“权利请求编排”：各模块返回本模块数据；一期收尾 A1，设计变更 iteration-4 #306）：
 * 下载时经各模块只读接口实时汇总——账号、地址、同意、登录设备与隐私请求（用户）、站内信（通知）、客服工单（客服）、订单与售后摘要
 * （交易、售后：按法定保留的记录同样属于本人数据，访问请求一并提供）。不在服务端另存导出副本；每次下载先由用户模块校验请求归属与 30 天有效期。
 */
@Component
class PrivacyExportAssembler {

    static final int MAX_PAGES = 10;
    static final int PAGE_SIZE = 50;

    private final PrivacyRequestApi requests;
    private final NotificationPrivacyApi notifications;
    private final BuyerCaseApi cases;
    private final BuyerOrderApi orders;
    private final AftersaleBuyerApi aftersales;

    PrivacyExportAssembler(
            PrivacyRequestApi requests,
            NotificationPrivacyApi notifications,
            BuyerCaseApi cases,
            BuyerOrderApi orders,
            AftersaleBuyerApi aftersales) {
        this.requests = requests;
        this.notifications = notifications;
        this.cases = cases;
        this.orders = orders;
        this.aftersales = aftersales;
    }

    record OrderItem(
            String orderNo,
            String parentOrderNo,
            String status,
            String payAmount,
            Instant createdAt,
            List<String> items) {}

    record ReturnItem(
            String aftersaleNo, String orderNo, String type, String status, String refundTotal, Instant createdAt) {}

    record CaseItem(String caseNo, String type, String subject, String status, String orderNo, Instant createdAt) {}

    record MessageItem(String title, String body, Instant createdAt, boolean read) {}

    /** 下载内容（买家本人的数据；toString 不输出明细）。 */
    record DataExport(
            String requestNo,
            Instant generatedAt,
            PrivacyRequestApi.UserDataExport account,
            List<MessageItem> messages,
            List<CaseItem> supportRequests,
            List<OrderItem> orders,
            List<ReturnItem> returns) {

        @Override
        public String toString() {
            return "DataExport[requestNo=" + requestNo + "]";
        }
    }

    DataExport assemble(long userId, String requestNo) {
        PrivacyRequestApi.UserDataExport account = requests.exportData(userId, requestNo);
        List<MessageItem> messages = notifications.exportInbox("BUYER", userId).stream()
                .map(m -> new MessageItem(m.title(), m.body(), m.createdAt(), m.read()))
                .toList();
        List<CaseItem> caseItems = new ArrayList<>();
        for (int p = 1; p <= MAX_PAGES; p++) {
            PageResult<CaseSummaryView> page =
                    cases.listMyCases(userId, new BuyerCaseApi.CaseListQuery(null, null, new PageQuery(p, PAGE_SIZE)));
            page.items()
                    .forEach(c -> caseItems.add(new CaseItem(
                            c.caseNo(), c.type().name(), c.subject(), c.status().name(), c.orderNo(), c.createdAt())));
            if ((long) p * PAGE_SIZE >= page.total()) {
                break;
            }
        }
        List<OrderItem> orderItems = new ArrayList<>();
        for (int p = 1; p <= MAX_PAGES; p++) {
            PageResult<BuyerOrderApi.OrderCardView> page =
                    orders.list(userId, BuyerOrderTab.ALL, new PageQuery(p, PAGE_SIZE));
            page.items()
                    .forEach(o -> orderItems.add(new OrderItem(
                            o.orderNo(),
                            o.parentOrderNo(),
                            o.status().name(),
                            money(o.payAmount()),
                            o.createdAt(),
                            o.lines() == null
                                    ? List.of()
                                    : o.lines().stream().map(l -> l.title()).toList())));
            if ((long) p * PAGE_SIZE >= page.total()) {
                break;
            }
        }
        List<ReturnItem> returnItems = new ArrayList<>();
        for (int p = 1; p <= MAX_PAGES; p++) {
            PageResult<AftersaleSummaryView> page = aftersales.list(
                    userId,
                    new AftersaleListQuery(null, null, null, null, null, null, null, new PageQuery(p, PAGE_SIZE)));
            page.items()
                    .forEach(a -> returnItems.add(new ReturnItem(
                            a.aftersaleNo(),
                            a.orderNo(),
                            a.type().name(),
                            a.status().name(),
                            money(a.refundTotal()),
                            a.createdAt())));
            if ((long) p * PAGE_SIZE >= page.total()) {
                break;
            }
        }
        return new DataExport(requestNo, account.generatedAt(), account, messages, caseItems, orderItems, returnItems);
    }

    private static String money(Money m) {
        return m == null
                ? null
                : m.amount().toPlainString() + " " + m.currency().getCurrencyCode();
    }
}
