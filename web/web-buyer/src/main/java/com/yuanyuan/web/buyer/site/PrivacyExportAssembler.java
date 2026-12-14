package com.yuanyuan.web.buyer.site;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.ComplaintView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
import com.yuanyuan.payment.api.SavedMethodApi;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.user.api.BuyerAssetApi;
import com.yuanyuan.user.api.PrivacyRequestApi;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 访问 / 导出请求的数据下载（隐私与合规“权利请求编排”：各模块返回本模块数据；一期收尾 A1，设计变更 iteration-4 #306）：
 * 下载时经各模块只读接口实时汇总——账号、地址、同意、登录设备与隐私请求（用户）、站内信（通知）、客服工单（客服）、订单与售后摘要
 * （交易、售后：按法定保留的记录同样属于本人数据，访问请求一并提供）、已保存的支付方式（支付：品牌、尾号、有效期，一期收尾切片 F #398）、评价（商品：迭代 5 切片 5B）、买家资产（用户：切片 U1）。不在服务端另存导出副本；每次下载先由用户模块校验请求归属与 30 天有效期。
 */
@Component
class PrivacyExportAssembler {

    /**
     * 订单、售后、工单各自最多导出 MAX_PAGES × PAGE_SIZE = 10,000 条（变更 iteration-5 #836）。原来是 10 × 50 = 500 条、超出静默截断：
     * 访问 / 导出请求要给本人的全部数据，少给而不说明不合规。个人买家到不了一万条；真到了记 ERROR（只带类别与总数），人工补导。
     */
    static final int MAX_PAGES = 100;

    static final int PAGE_SIZE = 100;

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PrivacyExportAssembler.class);

    /** 翻到上限还有剩余：记 ERROR（不带用户标识以外的个人信息）。 */
    static boolean truncated(String kind, long total) {
        if (total > (long) MAX_PAGES * PAGE_SIZE) {
            log.error("privacy export truncated: kind={} total={} exported={}", kind, total, MAX_PAGES * PAGE_SIZE);
            return true;
        }
        return false;
    }

    private final PrivacyRequestApi requests;
    private final NotificationPrivacyApi notifications;
    private final BuyerCaseApi cases;
    private final BuyerOrderApi orders;
    private final AftersaleBuyerApi aftersales;
    private final SavedMethodApi savedMethods;
    private final CustomerReviewApi reviews;
    private final BuyerAssetApi assets;
    private final ProductBuyerApi products;
    private final ServiceWorkOrderOpsApi.BuyerServiceApi services;

    PrivacyExportAssembler(
            PrivacyRequestApi requests,
            NotificationPrivacyApi notifications,
            BuyerCaseApi cases,
            BuyerOrderApi orders,
            AftersaleBuyerApi aftersales,
            SavedMethodApi savedMethods,
            CustomerReviewApi reviews,
            BuyerAssetApi assets,
            ProductBuyerApi products,
            ServiceWorkOrderOpsApi.BuyerServiceApi services) {
        this.assets = assets;
        this.products = products;
        this.services = services;
        this.savedMethods = savedMethods;
        this.reviews = reviews;
        this.requests = requests;
        this.notifications = notifications;
        this.cases = cases;
        this.orders = orders;
        this.aftersales = aftersales;
    }

    record ExportOrder(
            String orderNo,
            String parentOrderNo,
            String status,
            String payAmount,
            Instant createdAt,
            List<String> items) {}

    record ExportReturn(
            String aftersaleNo, String orderNo, String type, String status, String refundTotal, Instant createdAt) {}

    record ExportCase(
            String caseNo,
            String type,
            String subject,
            String status,
            String orderNo,
            Instant createdAt,
            ExportComplaint complaint) {}

    /** 本人投诉的内容与裁决（变更 iteration-5 #185）；证据只列文件名，不放签名地址（签名地址是凭证，不进长期文件）。 */
    record ExportComplaint(
            String target,
            String reason,
            String description,
            List<String> evidenceFiles,
            String ruling,
            String rulingReason,
            Instant ruledAt) {}

    record ExportMessage(String title, String body, Instant createdAt, boolean read) {}

    /** 保存过的通知偏好（迭代 6 切片 6B，变更 iteration-5 #162）。 */
    record ExportNotificationPreference(
            String category, String channel, boolean optedIn, String source, Instant updatedAt) {}

    record ExportPaymentMethod(String method, String brand, String last4, Integer expMonth, Integer expYear) {}

    /** 本人的评价与追评（迭代 5 切片 5B，变更 iteration-5 #46）。 */
    record ExportReview(
            String reviewId,
            boolean followUp,
            String product,
            Integer rating,
            String content,
            String status,
            Instant createdAt,
            Instant publishedAt) {}

    /** 收藏（切片 U1，变更 iteration-5 #210）；商品标题下载时取，已删除的商品为空。 */
    record ExportFavorite(String productId, String product, Instant savedAt) {}

    record ExportRecentView(String productId, String product, Instant viewedAt) {}

    record ExportStockAlert(
            String productId,
            String offerId,
            String product,
            String status,
            Instant subscribedAt,
            Instant notifiedAt,
            Instant expiresAt) {}

    /** 上门服务的完工照片、签名（变更 iteration-5 #284）；fileUrl 为短时签名地址（10 分钟）。 */
    record ExportServiceProof(String workOrderNo, String orderNo, String proofType, String fileUrl, Instant at) {}

    /** 下载内容（买家本人的数据；toString 不输出明细）。 */
    record PrivacyDataExport(
            String requestNo,
            Instant generatedAt,
            PrivacyRequestApi.UserDataExport account,
            List<ExportMessage> messages,
            List<ExportCase> supportRequests,
            List<ExportOrder> orders,
            List<ExportReturn> returns,
            List<ExportPaymentMethod> savedPaymentMethods,
            List<ExportReview> reviews,
            List<ExportNotificationPreference> notificationPreferences,
            List<ExportFavorite> favorites,
            List<ExportRecentView> recentlyViewed,
            List<ExportStockAlert> stockAlerts,
            List<ExportServiceProof> serviceProofs) {

        @Override
        public String toString() {
            return "PrivacyDataExport[requestNo=" + requestNo + "]";
        }
    }

    static ExportCase exportCase(BuyerCaseApi cases, long userId, CaseSummaryView c) {
        ExportComplaint complaint = null;
        if (c.type() == CaseType.COMPLAINT) {
            ComplaintView v = cases.caseDetail(userId, c.caseNo()).complaint();
            if (v != null) {
                complaint = new ExportComplaint(
                        v.target() == null ? null : v.target().name(),
                        v.reasonCode(),
                        v.description(),
                        v.evidenceUrls() == null
                                ? List.of()
                                : v.evidenceUrls().stream()
                                        .map(PrivacyExportAssembler::fileName)
                                        .toList(),
                        v.ruling() == null ? null : v.ruling().name(),
                        v.rulingReason(),
                        v.ruledAt());
            }
        }
        return new ExportCase(
                c.caseNo(), c.type().name(), c.subject(), c.status().name(), c.orderNo(), c.createdAt(), complaint);
    }

    /** 对象键或签名地址的文件名（去掉查询串与路径）。 */
    static String fileName(String urlOrKey) {
        int q = urlOrKey.indexOf('?');
        String path = q < 0 ? urlOrKey : urlOrKey.substring(0, q);
        return path.substring(path.lastIndexOf('/') + 1);
    }

    PrivacyDataExport assemble(long userId, String requestNo) {
        PrivacyRequestApi.UserDataExport account = requests.exportData(userId, requestNo);
        List<ExportMessage> messages = notifications.exportInbox("BUYER", userId).stream()
                .map(m -> new ExportMessage(m.title(), m.body(), m.createdAt(), m.read()))
                .toList();
        List<ExportCase> caseItems = exportCases(userId);
        List<ExportOrder> orderItems = exportOrders(userId);
        List<ExportReturn> returnItems = exportReturns(userId);
        List<ExportPaymentMethod> methods = savedMethods.listSavedMethods(userId).stream()
                .map(m -> new ExportPaymentMethod(
                        m.method() == null ? null : m.method().name(), m.brand(), m.last4(), m.expMonth(), m.expYear()))
                .toList();
        List<ExportReview> reviewItems = exportReviews(userId);
        BuyerAssetApi.AssetExport saved = assets.exportAssets(userId);
        Map<Long, String> titles = productTitles(saved);
        return new PrivacyDataExport(
                requestNo,
                account.generatedAt(),
                account,
                messages,
                caseItems,
                orderItems,
                returnItems,
                methods,
                reviewItems,
                notifications.exportPreferences("BUYER", userId).stream()
                        .map(p -> new ExportNotificationPreference(
                                p.category(), p.channel(), p.optedIn(), p.source(), p.updatedAt()))
                        .toList(),
                saved.favorites().stream()
                        .map(f -> new ExportFavorite(
                                String.valueOf(f.productId()), titles.get(f.productId()), f.createdAt()))
                        .toList(),
                saved.views().stream()
                        .map(v -> new ExportRecentView(
                                String.valueOf(v.productId()), titles.get(v.productId()), v.viewedAt()))
                        .toList(),
                exportStockAlerts(saved, titles),
                services.exportProofs(userId).stream()
                        .map(p -> new ExportServiceProof(p.workOrderNo(), p.orderNo(), p.proofType(), p.url(), p.at()))
                        .toList());
    }

    /** 分页导出本人的客服案件（投诉带详情），超过上限记日志截断。 */
    private List<ExportCase> exportCases(long userId) {
        List<ExportCase> caseItems = new ArrayList<>();
        for (int p = 1; p <= MAX_PAGES; p++) {
            PageResult<CaseSummaryView> page =
                    cases.listMyCases(userId, new BuyerCaseApi.CaseListQuery(null, null, new PageQuery(p, PAGE_SIZE)));
            page.items().forEach(c -> caseItems.add(exportCase(cases, userId, c)));
            if ((long) p * PAGE_SIZE >= page.total() || (p == MAX_PAGES && truncated("cases", page.total()))) {
                break;
            }
        }
        return caseItems;
    }

    /** 分页导出本人订单（含商品标题），超过上限记日志截断。 */
    private List<ExportOrder> exportOrders(long userId) {
        List<ExportOrder> orderItems = new ArrayList<>();
        for (int p = 1; p <= MAX_PAGES; p++) {
            PageResult<BuyerOrderApi.OrderCardView> page =
                    orders.list(userId, BuyerOrderTab.ALL, new PageQuery(p, PAGE_SIZE));
            page.items()
                    .forEach(o -> orderItems.add(new ExportOrder(
                            o.orderNo(),
                            o.parentOrderNo(),
                            o.status().name(),
                            money(o.payAmount()),
                            o.createdAt(),
                            o.lines() == null
                                    ? List.of()
                                    : o.lines().stream().map(l -> l.title()).toList())));
            if ((long) p * PAGE_SIZE >= page.total() || (p == MAX_PAGES && truncated("orders", page.total()))) {
                break;
            }
        }
        return orderItems;
    }

    /** 分页导出本人售后单，超过上限记日志截断。 */
    private List<ExportReturn> exportReturns(long userId) {
        List<ExportReturn> returnItems = new ArrayList<>();
        for (int p = 1; p <= MAX_PAGES; p++) {
            PageResult<AftersaleSummaryView> page = aftersales.list(
                    userId,
                    new AftersaleListQuery(null, null, null, null, null, null, null, new PageQuery(p, PAGE_SIZE)));
            page.items()
                    .forEach(a -> returnItems.add(new ExportReturn(
                            a.aftersaleNo(),
                            a.orderNo(),
                            a.type().name(),
                            a.status().name(),
                            money(a.refundTotal()),
                            a.createdAt())));
            if ((long) p * PAGE_SIZE >= page.total() || (p == MAX_PAGES && truncated("returns", page.total()))) {
                break;
            }
        }
        return returnItems;
    }

    /** 收藏、浏览记录、到货提醒涉及商品的标题（商品 id → 标题）。 */
    private Map<Long, String> productTitles(BuyerAssetApi.AssetExport saved) {
        Map<Long, String> titles = new HashMap<>();
        products.batchGetCards(Stream.of(
                                saved.favorites().stream().map(BuyerAssetApi.FavoriteView::productId),
                                saved.views().stream().map(BuyerAssetApi.ViewedProduct::productId),
                                saved.stockAlerts().stream().map(BuyerAssetApi.StockAlertView::productId))
                        .flatMap(s -> s)
                        .distinct()
                        .toList())
                .forEach(c -> titles.put(c.productId(), c.title()));
        return titles;
    }

    /** 本人发表的评价与追评（seq = 1 为首评）。 */
    private List<ExportReview> exportReviews(long userId) {
        return reviews.exportForPrivacy(userId).stream()
                .map(r -> new ExportReview(
                        String.valueOf(r.reviewId()),
                        r.seq() == 1,
                        r.title(),
                        r.rating(),
                        r.content(),
                        r.status().name(),
                        r.createdAt(),
                        r.publishedAt()))
                .toList();
    }

    /** 到货提醒（带商品标题）。 */
    private static List<ExportStockAlert> exportStockAlerts(BuyerAssetApi.AssetExport saved, Map<Long, String> titles) {
        return saved.stockAlerts().stream()
                .map(a -> new ExportStockAlert(
                        String.valueOf(a.productId()),
                        String.valueOf(a.offerId()),
                        titles.get(a.productId()),
                        a.status().name(),
                        a.subscribedAt(),
                        a.notifiedAt(),
                        a.expiresAt()))
                .toList();
    }

    private static String money(Money m) {
        return m == null
                ? null
                : m.amount().toPlainString() + " " + m.currency().getCurrencyCode();
    }
}
