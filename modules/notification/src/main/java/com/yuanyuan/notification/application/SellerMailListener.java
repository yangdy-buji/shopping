package com.yuanyuan.notification.application;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.merchant.SellerProfileReviewDue;
import com.yuanyuan.events.merchant.SellerSuspended;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 发给在用店长的邮件：资料定期复核的提醒与暂停（iteration-5 #1069，法定通知）、商品审核结果（#1074）；不受事件邮件开关控制。 */
@Component
class SellerMailListener {

    private final SellerAccountApi accounts;
    private final NotificationSendApi sender;
    private final String sellerUrl;

    SellerMailListener(
            SellerAccountApi accounts,
            NotificationSendApi sender,
            @Value("${shop.seller.base-url:http://localhost:8003}") String sellerUrl) {
        this.accounts = accounts;
        this.sender = sender;
        this.sellerUrl = sellerUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(SellerProfileReviewDue e) {
        send(
                "SELLER_PROFILE_REVIEW",
                e.eventId(),
                e.sellerId(),
                Map.of(
                        "sellerName", e.sellerName(),
                        "dueOn", e.dueOn().toString(),
                        "suspendOn", e.suspendOn().toString(),
                        "loginUrl", sellerUrl));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(SellerSuspended e) {
        send(
                "SELLER_SUSPENDED",
                e.eventId(),
                e.sellerId(),
                Map.of("sellerName", e.sellerName(), "loginUrl", sellerUrl));
    }

    /** 商家看不到平台后台，审核通过后要回来设置售价和库存，所以要通知；自营和外部发品工具的提交由 {@link ListingMailListener} 处理。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ProductSubmissionReviewed e) {
        if (e.sellerId() == MerchantApi.SELF_SELLER_ID || e.listingTaskId() != null) {
            return;
        }
        boolean zh = SiteContext.chinaSite();
        send(
                "SELLER_PRODUCT_REVIEWED",
                e.eventId(),
                e.sellerId(),
                Map.of(
                        "resultText", e.approved() ? (zh ? "已通过审核" : "approved") : (zh ? "没有通过审核" : "not approved"),
                        "nextStep",
                                e.approved()
                                        ? (zh
                                                ? "如果是新商品，设置售价和库存后就可以上架。"
                                                : "For a new product, set the price and stock, then put it on sale.")
                                        : (zh
                                                ? "原因写在提交记录里，修改后可以重新提交。"
                                                : "See the reason under your submissions, then edit and submit again."),
                        "loginUrl", sellerUrl + "/products/submissions"));
    }

    private void send(String template, String eventId, long sellerId, Map<String, String> vars) {
        accounts.listStaff(sellerId).stream()
                .filter(s -> s.role() == SellerRole.OWNER && "ACTIVE".equals(s.status()))
                .forEach(s -> sender.sendForEvent(
                        new SendNowCommand(
                                eventId + ":" + s.staffId(),
                                template,
                                "EMAIL",
                                "SELLER_STAFF",
                                s.staffId(),
                                s.email(),
                                vars),
                        // 员工 id 不是买家 id，不能拿去查语言偏好
                        new SendOptions(null, SiteContext.chinaSite() ? "zh-CN" : "en-US", null)));
    }
}
