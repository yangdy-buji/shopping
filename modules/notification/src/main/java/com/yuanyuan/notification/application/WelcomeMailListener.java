package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.user.UserRegistered;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 欢迎邮件（通知 §2，变更 iteration-5 #484，取代 #347 的推后）：UserRegistered → WELCOME。交易类，不含促销内容；社交登录与验证码注册发同一个事件，
 * 不用分开接。每个账号一封（requestId = WELCOME:{userId}，重投不重复）。账号没有邮箱或解析不到时跳过，不让事件一直未完成。
 */
@Component
@NoLockRetry
class WelcomeMailListener {

    private static final Logger log = LoggerFactory.getLogger(WelcomeMailListener.class);
    static final String TEMPLATE = "WELCOME";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    WelcomeMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(UserRegistered e) {
        if (!mappings.templates("UserRegistered", "BUYER").contains(TEMPLATE)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.userId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("welcome mail skipped, no recipient: user={}", e.userId());
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("accountUrl", buyerBaseUrl + "/account");
        v.put("helpUrl", buyerBaseUrl + "/help");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.userId(),
                TEMPLATE,
                "EMAIL",
                "BUYER",
                e.userId(),
                to.get().email(),
                v));
    }
}
