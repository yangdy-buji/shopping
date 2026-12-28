package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.DelayNoticeSent;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.ShipmentCancelRequired;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 履约邮件（通知与统计 §2；设计变更 iteration-3 #55）：
 * <ul>
 *   <li>ORDER_SHIPPED：每个包裹一封（PackageShipped），含该包裹的商品、承运商、运单号、预计送达与查询链接；OrderShipped 只推进子单状态，不发邮件</li>
 *   <li>SHIPMENT_DELAYED / SHIPMENT_DELAY_CONSENT_REQUIRED：FTC 延迟通知（DelayNoticeSent），按 consentRequired 选模板，入口是免登录回复页 /delay-response?token=（变更 iteration-5 #172），订单详情也可回复</li>
 *   <li>ORDER_AUTO_CANCELED：超期未同意或商家超期 5 天的自动取消（ShipmentCancelRequired，买家主动取消不再另发）</li>
 * </ul>
 * 映射以 event_template_mapping 为准；收件人经 RecipientResolver 按 buyerId 解析，邮件内容只取事件负载；发送按 requestId 幂等。
 */
@Component
@NoLockRetry
class FulfillmentMailListener {

    private static final Logger log = LoggerFactory.getLogger(FulfillmentMailListener.class);
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a", Locale.US);
    private static final Set<String> AUTO_CANCEL_REASONS = Set.of("DELAY_NOT_CONSENTED", "SELLER_OVERDUE");

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    FulfillmentMailListener(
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
    void on(PackageShipped e) {
        if (NoticeText.pickup(e)) {
            return;
        }
        send(
                "PackageShipped",
                "ORDER_SHIPPED",
                "ORDER_SHIPPED:" + e.packageNo(),
                e.buyerId(),
                shippedVariables(e, buyerBaseUrl));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(DelayNoticeSent e) {
        String template = e.consentRequired() ? "SHIPMENT_DELAY_CONSENT_REQUIRED" : "SHIPMENT_DELAYED";
        send(
                "DelayNoticeSent",
                template,
                template + ":" + e.deliveryNo() + ":" + e.seq(),
                e.buyerId(),
                delayVariables(e, buyerBaseUrl));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ShipmentCancelRequired e) {
        if (!AUTO_CANCEL_REASONS.contains(e.reason())) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("orderUrl", buyerBaseUrl + "/orders/" + e.orderNo());
        send("ShipmentCancelRequired", "ORDER_AUTO_CANCELED", "ORDER_AUTO_CANCELED:" + e.deliveryNo(), e.buyerId(), v);
    }

    private void send(
            String eventType, String template, String requestId, long buyerId, Map<String, String> variables) {
        if (!mappings.templates(eventType, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(buyerId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("fulfillment mail skipped, no recipient: template={}", template);
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, template, "EMAIL", "BUYER", buyerId, to.get().email(), variables));
    }

    static Map<String, String> shippedVariables(PackageShipped e, String baseUrl) {
        StringBuilder items = new StringBuilder();
        List<PackageLineBrief> lines = e.lines() == null ? List.of() : e.lines();
        for (PackageLineBrief l : lines) {
            items.append("- ")
                    .append(l.title() == null || l.title().isBlank() ? "Item" : l.title())
                    .append(" x ")
                    .append(l.quantity().value().stripTrailingZeros().toPlainString())
                    .append('\n');
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("itemsText", items.toString().stripTrailing());
        v.put("carrierName", e.carrierCode() == null ? "" : e.carrierCode());
        v.put("trackingNo", e.trackingNo() == null ? "" : e.trackingNo());
        v.put("trackingUrl", e.trackingUrl() == null ? baseUrl + "/orders/" + e.orderNo() : e.trackingUrl());
        v.put("estimatedDeliveryLine", estimate(e.estimatedDeliveryFrom(), e.estimatedDeliveryTo()));
        v.put("orderUrl", baseUrl + "/orders/" + e.orderNo());
        return v;
    }

    static String estimate(LocalDate from, LocalDate to) {
        if (from == null) {
            return "";
        }
        if (to == null || to.equals(from)) {
            return "Estimated delivery: " + DATE.format(from) + "\n";
        }
        return "Estimated delivery: " + DATE.format(from) + " - " + DATE.format(to) + "\n";
    }

    static Map<String, String> delayVariables(DelayNoticeSent e, String baseUrl) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("originalShipBy", e.originalShipBy() == null ? "" : DATE.format(e.originalShipBy()));
        v.put("newShipBy", e.newShipBy() == null ? "" : DATE.format(e.newShipBy()));
        v.put(
                "newShipByLine",
                e.newShipBy() == null
                        ? "We are not able to give a new ship date at this time."
                        : "The new expected ship date is " + DATE.format(e.newShipBy()) + ".");
        v.put("consentDeadline", dateTime(e.consentDeadlineAt()));
        v.put("orderUrl", baseUrl + "/orders/" + e.orderNo());
        v.put(
                "respondUrl",
                e.respondToken() == null
                        ? baseUrl + "/orders/" + e.orderNo()
                        : baseUrl + "/delay-response?token="
                                + URLEncoder.encode(e.respondToken(), StandardCharsets.UTF_8));
        return v;
    }

    /** 截止是具体时刻，不只写日期：写“Dec 12”而当天上午截止，买家当天下午回复就过期了。 */
    static String dateTime(Instant i) {
        return i == null ? "" : DATE_TIME.format(i.atZone(BUSINESS_ZONE)) + " PT";
    }
}
