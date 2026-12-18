package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.PaymentLabels;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.domain.ext.TemplateSelectExt;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestRow;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import tools.jackson.databind.json.JsonMapper;

/**
 * 交易邮件（通知与统计 §2；设计变更 iteration-2 #30）：
 * <ul>
 *   <li>ORDER_CONFIRMED（含收据）：OrderPaid 按子单到达，先在 notification_order_digest 登记子单摘要，收齐 orderCountInParent 个子单、
 *       且已收到同父单 PaySucceeded 的支付方式摘要后，按父单发一封；两类事件都可能是最后到达者，都会尝试发送，发送按 requestId（ORDER_CONFIRMED:父单号）幂等</li>
 *   <li>PAID_AFTER_CLOSED：说明订单已关闭、款项自动原路退回；由 RefundSucceeded（PAID_AFTER_CLOSED）触发，买家取自 OrderCreated 登记</li>
 * </ul>
 * 映射以 event_template_mapping 为准（停用即不发）；收件地址经 RecipientResolver 由用户模块解析，本模块不留存邮箱，发送日志只存地址哈希。
 */
@Component
@NoLockRetry
class TradeMailListener {

    private static final Logger log = LoggerFactory.getLogger(TradeMailListener.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    /**
     * 下单时刻带时区（如 “Dec 17, 2026, 9:05 PM PST”）：只写日期时，业务日时区与买家所在时区不同会差一天
     * （买家验收：邮件 Dec 17、订单详情 Dec 18）。
     */
    private static final DateTimeFormatter PLACED_AT = DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a z", Locale.US);

    private final OrderDigestMapper digests;
    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final IdGenerator ids;
    private final Clock clock;
    private final String buyerBaseUrl;
    private final ExtensionExecutor extensions;

    TradeMailListener(
            OrderDigestMapper digests,
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            ExtensionExecutor extensions) {
        this.extensions = extensions;
        this.digests = digests;
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.ids = ids;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    /**
     * 子单摘要（只含商品标题与金额，不含收件地址与卡号）。
     *
     * @param bizCode 子单业务身份（OrderPaid.bizCode，模板选择扩展用，平台 SPI 计划 R3）；本字段之前登记的摘要没有，读出为空
     */
    record OrderDigest(
            String orderNo,
            List<Line> lines,
            String itemAmount,
            String discountAmount,
            String freightAmount,
            String taxAmount,
            String regulatoryFeeAmount,
            String payAmount,
            boolean taxEstimated,
            Instant paidAt,
            String bizCode) {}

    /**
     * @param tags 行标签与属性（模板选择用）；部署前登记的摘要没有，读出为空
     * @param itemAmount 单价 × 数量（优惠与税前），商品行展示它，各行相加等于 Items subtotal（变更 iteration-5 #698）；部署前登记的摘要没有，退回 payAmount
     */
    record Line(String title, String quantity, String payAmount, Map<String, String> tags, String itemAmount) {
        String shown() {
            return itemAmount == null ? payAmount : itemAmount;
        }
    }

    record PaymentDigest(String brief) {}

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderPaid e) {
        List<Line> lines = new ArrayList<>();
        for (OrderLineBrief l : e.lines()) {
            Map<String, String> tags = new LinkedHashMap<>(l.tagsOrEmpty());
            if (l.extAttrs() != null) {
                tags.putAll(l.extAttrs());
            }
            lines.add(new Line(
                    l.title(),
                    l.quantity().toString(),
                    l.payAmount().toPlainString(),
                    tags,
                    l.itemAmountOrPay().toPlainString()));
        }
        OrderDigest d = new OrderDigest(
                e.bizNo(),
                lines,
                e.itemAmount().toPlainString(),
                e.discountAmount().toPlainString(),
                e.freightAmount().toPlainString(),
                e.taxAmount().toPlainString(),
                e.regulatoryFeeAmount().toPlainString(),
                e.payAmount().toPlainString(),
                e.taxEstimated(),
                e.paidAt(),
                e.bizCode());
        digests.insertIgnore(
                ids.nextId(),
                e.parentOrderNo(),
                e.bizNo(),
                "ORDER",
                e.userId(),
                e.orderCountInParent(),
                JSON.writeValueAsString(d),
                now());
        registered(e.parentOrderNo());
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PaySucceeded e) {
        if (!"NORMAL".equals(e.bizType())) {
            return;
        }
        String brief = paymentBrief(e.method(), e.cardBrand(), e.cardLast4());
        digests.insertIgnore(
                ids.nextId(),
                e.parentOrderNo(),
                "",
                "PAYMENT",
                0,
                0,
                JSON.writeValueAsString(new PaymentDigest(brief)),
                now());
        registered(e.parentOrderNo());
    }

    /**
     * 监听器不开事务（review 跟进 C，变更 iteration-4 #190）：摘要登记（INSERT IGNORE，幂等）随语句自动提交，再判断是否收齐。
     * 并发的 OrderPaid / PaySucceeded 中后写入的一方一定能读到全部登记；发送按 requestId 幂等，两方都尝试也只发一封。
     * 发送异常照常抛出，由事件发布登记重投（登记幂等、发送日志去重）。
     */
    private void registered(String parentOrderNo) {
        trySendConfirmation(parentOrderNo);
    }

    /** 收齐全部子单与支付方式摘要后按父单发一封 ORDER_CONFIRMED。 */
    void trySendConfirmation(String parentOrderNo) {
        List<OrderDigestRow> rows = digests.selectList(new QueryWrapper<OrderDigestRow>()
                .eq("parent_order_no", parentOrderNo)
                .orderByAsc("id"));
        List<OrderDigestRow> orders =
                rows.stream().filter(r -> "ORDER".equals(r.kind)).toList();
        Optional<OrderDigestRow> payment =
                rows.stream().filter(r -> "PAYMENT".equals(r.kind)).findFirst();
        if (orders.isEmpty() || payment.isEmpty() || orders.size() < orders.getFirst().expectedCount) {
            return;
        }
        List<String> templates = mappings.templates("OrderPaid", "BUYER");
        if (!templates.contains("ORDER_CONFIRMED")) {
            return;
        }
        long userId = orders.getFirst().userId;
        Optional<RecipientResolver.Recipient> to = recipients.resolve(userId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("order confirmation skipped, no recipient: parent={}", parentOrderNo);
            return;
        }
        List<OrderDigest> subs = orders.stream()
                .map(r -> JSON.readValue(r.payload, OrderDigest.class))
                .toList();
        PaymentDigest pay = JSON.readValue(payment.get().payload, PaymentDigest.class);
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                "ORDER_CONFIRMED:" + parentOrderNo,
                selectTemplate("ORDER_CONFIRMED", subs),
                "EMAIL",
                "BUYER",
                userId,
                to.get().email(),
                confirmationVariables(parentOrderNo, subs, pay.brief(), buyerBaseUrl)));
    }

    /**
     * TemplateSelectExt：按全部子单行的标签与属性选模板，无命中或失败用默认模板。业务身份取各子单身份的最近公共祖先（同父单级事件的口径，
     * 平台 SPI 计划 A3）；摘要没有身份（本字段之前登记的）时取站点身份。
     */
    private String selectTemplate(String defaultCode, List<OrderDigest> subs) {
        ExtFacts facts = ExtFacts.of(commonIdentity(subs));
        for (OrderDigest d : subs) {
            for (Line l : d.lines()) {
                Map<String, String> tags = l.tags() == null ? Map.of() : l.tags();
                facts.lineTags(tags).lineAttrs(tags);
            }
        }
        return extensions
                .first(TemplateSelectExt.class, facts.build(), x -> x.templateCode(defaultCode))
                .orElse(defaultCode);
    }

    static BizIdentity commonIdentity(List<OrderDigest> subs) {
        List<List<BizIdentity>> chains = subs.stream()
                .map(OrderDigest::bizCode)
                .filter(c -> c != null && !c.isBlank())
                .distinct()
                .map(c -> BizIdentity.of(c).chain())
                .toList();
        if (chains.isEmpty()) {
            return BizIdentityApi.forExtensions(null, 0L, null);
        }
        for (BizIdentity candidate : chains.getFirst()) {
            if (chains.stream().allMatch(ch -> ch.contains(candidate))) {
                return candidate;
            }
        }
        return BizIdentityApi.forExtensions(null, 0L, null);
    }

    static Map<String, String> confirmationVariables(
            String parentOrderNo, List<OrderDigest> subs, String paymentBrief, String baseUrl) {
        BigDecimal item = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        BigDecimal freight = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal reg = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        boolean estimated = false;
        StringBuilder items = new StringBuilder();
        Instant paidAt = null;
        for (int i = 0; i < subs.size(); i++) {
            OrderDigest d = subs.get(i);
            if (subs.size() > 1) {
                items.append("Shipment ")
                        .append(i + 1)
                        .append(" of ")
                        .append(subs.size())
                        .append(":\n");
            }
            for (Line l : d.lines()) {
                items.append("- ")
                        .append(l.title())
                        .append(" x ")
                        .append(l.quantity())
                        .append("  ")
                        .append(usd(new BigDecimal(l.shown())))
                        .append('\n');
            }
            item = item.add(new BigDecimal(d.itemAmount()));
            discount = discount.add(new BigDecimal(d.discountAmount()));
            freight = freight.add(new BigDecimal(d.freightAmount()));
            tax = tax.add(new BigDecimal(d.taxAmount()));
            reg = reg.add(new BigDecimal(d.regulatoryFeeAmount()));
            total = total.add(new BigDecimal(d.payAmount()));
            estimated |= d.taxEstimated();
            if (paidAt == null) {
                paidAt = d.paidAt();
            }
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", parentOrderNo);
        v.put("paidAt", paidAt == null ? "" : PLACED_AT.format(paidAt.atZone(BUSINESS_ZONE)));
        v.put("shipmentNote", subs.size() > 1 ? "Your order will arrive in " + subs.size() + " shipments." : "");
        v.put("itemsText", items.toString().stripTrailing());
        v.put("itemAmount", usd(item));
        v.put("discountAmount", discount.signum() == 0 ? usd(BigDecimal.ZERO) : "-" + usd(discount));
        v.put("freightAmount", usd(freight));
        v.put("taxAmount", usd(tax));
        // 零元单（应付为 0）不提示税为估算，与页面一致（变更 iteration-5 #783；staging 走查 B8-1）；非零元单照旧
        v.put("taxNote", estimated && total.signum() != 0 ? " (estimated)" : "");
        v.put("regulatoryFeeLine", reg.signum() == 0 ? "" : "State fees: " + usd(reg) + "\n");
        v.put("payAmount", usd(total));
        v.put("paymentMethod", paymentBrief == null ? "" : paymentBrief);
        v.put("orderUrl", baseUrl + "/orders/" + subs.getFirst().orderNo());
        return v;
    }

    /** 下单时登记父单号 → 买家（退款事件不带买家）。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderCreated e) {
        digests.insertIgnore(ids.nextId(), e.bizNo(), "", "CREATED", e.userId(), 0, "{}", now());
    }

    /** 关单后到账：支付侧全额自动退款（RefundSucceeded，refundBizType = PAID_AFTER_CLOSED）后给买家发说明邮件（决定 #63）。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(RefundSucceeded e) {
        if (!"PAID_AFTER_CLOSED".equals(e.refundBizType())) {
            return;
        }
        if (!mappings.templates("RefundSucceeded", "BUYER").contains("PAID_AFTER_CLOSED")) {
            return;
        }
        OrderDigestRow created = digests.selectOne(new QueryWrapper<OrderDigestRow>()
                .eq("parent_order_no", e.parentOrderNo())
                .eq("order_no", "")
                .eq("kind", "CREATED"));
        if (created == null) {
            log.warn("paid-after-closed mail skipped, buyer unknown: parent={}", e.parentOrderNo());
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(created.userId);
        if (to.isEmpty() || to.get().email() == null) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.parentOrderNo());
        v.put("paidAmount", usd(e.amount().amount()));
        v.put("shopUrl", buyerBaseUrl);
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                "PAID_AFTER_CLOSED:" + e.parentOrderNo(),
                "PAID_AFTER_CLOSED",
                "EMAIL",
                "BUYER",
                created.userId,
                to.get().email(),
                v));
    }

    static String usd(BigDecimal amount) {
        return NoticeText.money(Money.of(amount, SiteContext.currency()));
    }

    /** 邮件里的支付方式：“Visa ending in 4242”；PayPal 只写 PayPal。显示名统一用 {@link PaymentLabels}（UAT E8，变更 iteration-5 #752）。 */
    static String paymentBrief(String method, String brand, String last4) {
        if (PaymentLabels.isPayPal(method, brand)) {
            return "PayPal";
        }
        if (last4 == null || last4.isBlank()) {
            return PaymentLabels.method(method);
        }
        return PaymentLabels.brand(brand) + " ending in " + last4;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
