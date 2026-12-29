package com.yuanyuan.notification.application;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.merchant.SellerProfileReviewDue;
import com.yuanyuan.events.merchant.SellerSuspended;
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

/** 商家资料定期复核的提醒与暂停通知（iteration-5 #1069），发给在用的店长；法定通知，不受事件邮件开关控制。 */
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
