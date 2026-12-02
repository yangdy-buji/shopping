package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.CredentialPoolLow;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.VoucherExpiring;
import com.yuanyuan.events.fulfillment.VoucherRedeemed;
import com.yuanyuan.events.fulfillment.VoucherRedemptionReversed;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 服务券与数字凭证邮件（专题“虚拟商品与租赁”“二维码与发放”“安全发放”；通知与统计 VOUCHER_EXPIRY；迭代 5 切片 5A，变更 iteration-5 #22）：
 * <ul>
 *   <li>FulfillmentSucceeded(VOUCHER) → VOUCHER_ISSUED；(CREDENTIAL) → CREDENTIAL_ISSUED：只发“查看服务券 / 查看凭证”链接（需登录），
 *       不放二维码、券码或凭证内容
 *   <li>VoucherRedeemed → VOUCHER_REDEEMED（已核销 n 次，剩余 m 次）
 *   <li>VoucherExpiring → VOUCHER_EXPIRY（到期前提醒）
 *   <li>CredentialPoolLow → 运营邮件 CREDENTIAL_POOL_LOW（shop.notification.ops-email）
 * </ul>
 * 交易类消息（TRANSACTIONAL），不需营销同意、不夹带营销内容。映射与模板见 V202612223266。去重靠发送日志的 requestId。
 */
@Component
@NoLockRetry
class VirtualMailListener {

    private static final Logger log = LoggerFactory.getLogger(VirtualMailListener.class);
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US).withZone(SiteContext.businessZone());

    static final String VOUCHER_ISSUED = "VOUCHER_ISSUED";
    static final String CREDENTIAL_ISSUED = "CREDENTIAL_ISSUED";
    static final String VOUCHER_REDEEMED = "VOUCHER_REDEEMED";
    static final String VOUCHER_REDEMPTION_REVERSED = "VOUCHER_REDEMPTION_REVERSED";
    static final String VOUCHER_EXPIRY = "VOUCHER_EXPIRY";
    static final String CREDENTIAL_POOL_LOW = "CREDENTIAL_POOL_LOW";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;
    private final String adminBaseUrl;
    private final String opsEmail;

    VirtualMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl,
            @Value("${shop.notification.ops-email:}") String opsEmail) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.buyerBaseUrl = buyerBaseUrl;
        this.adminBaseUrl = adminBaseUrl;
        this.opsEmail = opsEmail;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(FulfillmentSucceeded e) {
        if (e.type() == FulfillmentType.VOUCHER) {
            Map<String, String> v = new LinkedHashMap<>();
            v.put("orderNo", e.orderNo());
            v.put("count", String.valueOf(e.units()));
            v.put("validTo", e.validTo() == null ? "" : DATE.format(e.validTo()));
            v.put("vouchersUrl", buyerBaseUrl + "/account/vouchers");
            send("FulfillmentSucceeded", VOUCHER_ISSUED, VOUCHER_ISSUED + ":" + e.orderNo(), e.buyerId(), v);
        } else if (e.type() == FulfillmentType.CREDENTIAL) {
            Map<String, String> v = new LinkedHashMap<>();
            v.put("orderNo", e.orderNo());
            v.put("count", String.valueOf(e.units()));
            v.put("codesUrl", buyerBaseUrl + "/account/codes?order=" + e.orderNo());
            send("FulfillmentSucceeded", CREDENTIAL_ISSUED, CREDENTIAL_ISSUED + ":" + e.orderNo(), e.buyerId(), v);
        }
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(VoucherRedeemed e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("uses", String.valueOf(e.uses()));
        v.put("remainingUses", String.valueOf(e.remainingUses()));
        v.put("voucherUrl", buyerBaseUrl + "/account/vouchers/" + e.voucherNo());
        send("VoucherRedeemed", VOUCHER_REDEEMED, VOUCHER_REDEEMED + ":" + e.redemptionNo(), e.buyerId(), v);
    }

    /** 撤销核销的更正邮件（变更 iteration-5 #325）：买家已收到“已核销”邮件。旧事件 buyerId 为 0 时 send 跳过。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(VoucherRedemptionReversed e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("remainingUses", String.valueOf(e.remainingUses()));
        v.put("voucherUrl", buyerBaseUrl + "/account/vouchers/" + e.voucherNo());
        send(
                "VoucherRedemptionReversed",
                VOUCHER_REDEMPTION_REVERSED,
                VOUCHER_REDEMPTION_REVERSED + ":" + e.redemptionNo(),
                e.buyerId(),
                v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(VoucherExpiring e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("remainingUses", String.valueOf(e.remainingUses()));
        v.put("validTo", e.validTo() == null ? "" : DATE.format(e.validTo()));
        v.put("voucherUrl", buyerBaseUrl + "/account/vouchers/" + e.voucherNo());
        send("VoucherExpiring", VOUCHER_EXPIRY, VOUCHER_EXPIRY + ":" + e.voucherNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CredentialPoolLow e) {
        if (!mappings.templates("CredentialPoolLow", "OPS").contains(CREDENTIAL_POOL_LOW)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", CREDENTIAL_POOL_LOW);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("offerId", String.valueOf(e.offerId()));
        v.put("available", String.valueOf(e.available()));
        v.put("threshold", String.valueOf(e.threshold()));
        v.put("adminUrl", adminBaseUrl + "/fulfillment/credentials?offerId=" + e.offerId());
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                CREDENTIAL_POOL_LOW + ":" + e.eventId(), CREDENTIAL_POOL_LOW, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }

    private void send(String eventType, String template, String requestId, long buyerId, Map<String, String> vars) {
        if (buyerId <= 0 || !mappings.templates(eventType, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(buyerId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("virtual mail skipped, no recipient: template={}", template);
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, template, "EMAIL", "BUYER", buyerId, to.get().email(), vars));
    }
}
