package com.yuanyuan.notification.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.product.ReviewInvitationDue;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 邀评邮件（通知与统计 §2 ReviewInvitationDue → REVIEW_INVITATION；迭代 5 切片 5B，变更 iteration-5 #43–#45）：
 * 每单一封（事件按子单发出，幂等键 REVIEW_INVITATION:{orderNo}）；同款都已评价时用 REVIEW_INVITATION_UPDATE。
 * 归类 TRANSACTIONAL（设计口径，待律师确认）：正文无促销内容，带单独的“不再邀请评价”一键链接与公司地址（sys_config site.legal.address），
 * 按 CAN-SPAM 两种解读都满足。收件人经 RecipientResolver 解析；硬退信 / 投诉抑制名单由发送服务统一处理。
 */
@Component
@NoLockRetry
class ReviewMailListener {

    static final String EVENT = "ReviewInvitationDue";
    static final String NEW = "REVIEW_INVITATION";
    static final String UPDATE = "REVIEW_INVITATION_UPDATE";

    private static final Logger log = LoggerFactory.getLogger(ReviewMailListener.class);

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final ObjectProvider<SysConfig> config;
    private final String buyerBaseUrl;

    ReviewMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            ObjectProvider<SysConfig> config,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.config = config;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ReviewInvitationDue e) {
        if (e.userId() <= 0 || e.items() == null || e.items().isEmpty()) {
            return;
        }
        String template = e.alreadyReviewed() ? UPDATE : NEW;
        if (!mappings.templates(EVENT, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.userId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("review invitation skipped, no recipient: order={}", e.orderNo());
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                "REVIEW_INVITATION:" + e.orderNo(),
                template,
                "EMAIL",
                "BUYER",
                e.userId(),
                to.get().email(),
                variables(e, buyerBaseUrl, companyAddress())));
    }

    private String companyAddress() {
        SysConfig c = config.getIfAvailable();
        return c == null ? "" : c.getString("site.legal.address", "");
    }

    static Map<String, String> variables(ReviewInvitationDue e, String baseUrl, String companyAddress) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("items", e.items().stream().map(i -> "- " + i.title()).collect(Collectors.joining("\n")));
        v.put(
                "reviewUrl",
                baseUrl + "/account/reviews?order=" + URLEncoder.encode(e.orderNo(), StandardCharsets.UTF_8));
        v.put(
                "optOutUrl",
                baseUrl + "/reviews/opt-out?token=" + URLEncoder.encode(e.optOutToken(), StandardCharsets.UTF_8));
        // 站内信只收站内相对路径（InboxDeliverer.safeLink），绝对地址会被清空；评价邀请目前只发邮件，这里先给相对路径（cn-#58）
        v.put("link", "/account/reviews?order=" + URLEncoder.encode(e.orderNo(), StandardCharsets.UTF_8));
        v.put("companyAddress", companyAddress == null ? "" : companyAddress);
        return v;
    }
}
