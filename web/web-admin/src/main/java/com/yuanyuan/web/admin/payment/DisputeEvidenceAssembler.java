package com.yuanyuan.web.admin.payment;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.payment.api.PaymentAdminApi.DisputeDetailView;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SellerOrderRowView;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 拒付举证材料自动汇总（支付“拒付”EvidenceAssembler；变更 iteration-4 #134，原 #43 待确认，用户决定 2026-11-02 按主流做法：Shopify 在拒付时自动附上
 * 订单、物流与签收、客户沟通与政策证据，商家核对后提交）。支付模块只依赖 config 与 channel-payment、读不到交易 / 履约 / 客服数据，按总纲“接口层可调多个模块
 * api”在 web-admin 聚合：
 *
 * <ul>
 *   <li>订单与行（交易 OpsOrderApi，父单下全部子单）→ product_description；付款时间、金额与支付事实（卡品牌尾号、3DS 等，支付 paymentFacts）进 uncategorized_text
 *   <li>收货信息（子单收货快照）→ customer_name、customer_email_address、shipping_address。Stripe 物流类拒付（product_not_received）以“送达地址与
 *       持卡人地址 / 签收证明一致”为核心证据，必须给完整收货地址与收件人姓名；电话不给（Stripe 证据不需要）。草稿只存支付库并发渠道，不进日志与审计
 *   <li>物流（履约 listPackages，正向包裹）→ shipping_carrier、shipping_tracking_number、shipping_date；签收证明（签收时间、签名、投递照片、签收邮编与收货邮编
 *       是否一致）进 uncategorized_text
 *   <li>客户沟通（客服 OpsCaseApi.queue 按子单号，工单号 / 类型 / 主题 / 状态 / 时间，不含对话正文）进 uncategorized_text
 *   <li>退款政策链接（买家站 /policies/returns，法律页面开关 site.legal-pages 开启时才给链接，否则只写政策要点）→ refund_policy_disclosure
 * </ul>
 * 下单 IP 与设备（customer_purchase_ip）交易不对外提供、billing_address 平台不保存，列入 unavailable 由运营按需补充。各来源失败只记入 unavailable，不影响其他部分。
 */
@Component
class DisputeEvidenceAssembler {

    private static final Logger log = LoggerFactory.getLogger(DisputeEvidenceAssembler.class);
    static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    static final int TEXT_MAX = 8000;

    /** 汇总结果：渠道证据字段（字段名 → 文本）与取不到的来源。 */
    record Assembled(Map<String, String> fields, List<String> unavailable) {}

    private final OpsOrderApi orders;
    private final FulfillmentApi fulfillment;
    private final OpsCaseApi cases;
    private final FeatureFlags flags;
    private final String buyerBaseUrl;

    DisputeEvidenceAssembler(
            OpsOrderApi orders,
            FulfillmentApi fulfillment,
            OpsCaseApi cases,
            FeatureFlags flags,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.cases = cases;
        this.flags = flags;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    Assembled assemble(DisputeDetailView d) {
        List<String> unavailable = new ArrayList<>();
        String parent = d.dispute().parentOrderNo();
        List<OrderDetailView> details = new ArrayList<>();
        Map<String, List<PackageView>> packages = new LinkedHashMap<>();
        List<CaseSummaryView> caseList = new ArrayList<>();
        try {
            for (SellerOrderRowView row : orders.search(new OpsOrderApi.OpsOrderQuery(
                            null, parent, null, null, null, null, null, new PageQuery(1, 50)))
                    .items()) {
                details.add(orders.detail(row.orderNo()));
            }
        } catch (RuntimeException e) {
            log.warn(
                    "dispute evidence: order source unavailable: dispute={}",
                    d.dispute().disputeNo(),
                    e);
            unavailable.add("order");
        }
        for (OrderDetailView o : details) {
            try {
                packages.put(o.orderNo(), fulfillment.listPackages(o.orderNo()));
            } catch (RuntimeException e) {
                log.warn("dispute evidence: packages unavailable: order={}", o.orderNo(), e);
                if (!unavailable.contains("shipping")) {
                    unavailable.add("shipping");
                }
            }
            try {
                caseList.addAll(cases.queue(new OpsCaseApi.CaseQueueQuery(
                                null, null, null, null, null, o.orderNo(), new PageQuery(1, 20)))
                        .items());
            } catch (RuntimeException e) {
                log.warn("dispute evidence: support cases unavailable: order={}", o.orderNo(), e);
                if (!unavailable.contains("support")) {
                    unavailable.add("support");
                }
            }
        }
        boolean policyLive;
        try {
            policyLive = flags.isOn("site.legal-pages", FlagContext.empty());
        } catch (RuntimeException e) {
            policyLive = false;
        }
        String policyUrl = policyLive ? stripSlash(buyerBaseUrl) + "/policies/returns" : null;
        return build(d, details, packages, caseList, policyUrl, unavailable);
    }

    /** 纯组装（单测覆盖）：按 Stripe 证据字段分段汇总，长文本统一写进 uncategorized_text。 */
    static Assembled build(
            DisputeDetailView d,
            List<OrderDetailView> details,
            Map<String, List<PackageView>> packages,
            List<CaseSummaryView> caseList,
            String refundPolicyUrl,
            List<String> unavailableIn) {
        List<String> unavailable = new ArrayList<>(unavailableIn);
        Map<String, String> f = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        appendDispute(text, d);
        ReceiverSnapshot receiver = appendOrders(text, f, details);
        // 收货信息（不含电话）
        if (receiver != null) {
            put(f, "customer_name", receiver.name());
            put(f, "customer_email_address", receiver.email());
            put(f, "shipping_address", address(receiver));
        } else {
            unavailable.add("shipping_address");
        }
        boolean anyPackage = appendShipping(text, f, packages, receiver);
        if (!anyPackage && !details.isEmpty()) {
            text.append("No package has left the warehouse for this order.\n");
        }
        boolean contacted = appendCommunication(text, caseList);
        f.put("refund_policy_disclosure", refundPolicy(contacted, refundPolicyUrl));
        if (refundPolicyUrl == null) {
            unavailable.add("refund_policy_url");
        }
        f.put("uncategorized_text", limit(text.toString()));
        unavailable.add("customer_purchase_ip");
        unavailable.add("billing_address");
        return new Assembled(f, List.copyOf(new LinkedHashSet<>(unavailable)));
    }

    /** 拒付摘要：父单号、争议金额、支付事实（卡品牌、3DS、AVS 等，由支付模块给出）。 */
    private static void appendDispute(StringBuilder text, DisputeDetailView d) {
        text.append("Order ").append(nz(d.dispute().parentOrderNo()));
        if (d.dispute().amount() != null) {
            text.append(", disputed amount ")
                    .append(d.dispute().amount().toPlainString())
                    .append(' ')
                    .append(d.dispute().amount().currency().getCurrencyCode());
        }
        text.append(".\n");
        if (d.paymentFacts() != null && !d.paymentFacts().isEmpty()) {
            text.append("Payment: ");
            text.append(String.join(
                    ", ",
                    d.paymentFacts().entrySet().stream()
                            .map(e -> "%s %s".formatted(e.getKey(), e.getValue()))
                            .toList()));
            text.append(".\n");
        }
    }

    /** 子单与行 → 文本与 product_description；返回第一份收货快照（同一父单的子单收货信息相同）。 */
    private static ReceiverSnapshot appendOrders(
            StringBuilder text, Map<String, String> f, List<OrderDetailView> details) {
        List<String> products = new ArrayList<>();
        ReceiverSnapshot receiver = null;
        for (OrderDetailView o : details) {
            if (receiver == null && o.receiver() != null) {
                receiver = o.receiver();
            }
            text.append("Sub-order ").append(o.orderNo()).append(": ").append(o.status());
            if (o.paidAt() != null) {
                text.append(", paid ").append(TIME.format(o.paidAt()));
            }
            if (o.price() != null && o.price().payAmount() != null) {
                text.append(", total ").append(o.price().payAmount().toPlainString());
            }
            if (o.closeReason() != null) {
                text.append(", closed (").append(o.closeReason()).append(')');
            }
            text.append(".\n");
            for (LineView l : o.lines() == null ? List.<LineView>of() : o.lines()) {
                products.add("%s x %s%s"
                        .formatted(
                                l.quantity().value().stripTrailingZeros().toPlainString(),
                                nz(l.title()),
                                l.payAmount() == null
                                        ? ""
                                        : " (%s)".formatted(l.payAmount().toPlainString())));
            }
        }
        if (!products.isEmpty()) {
            f.put("product_description", limit(String.join("\n", products)));
        }
        return receiver;
    }

    /**
     * 物流与签收证明：只取正向（OUTBOUND）且有运单号的包裹；发货日取最早的揽收（无揽收取出库）时间；签收邮编与收货地址邮编比对。
     * 返回是否有可举证的包裹。
     */
    private static boolean appendShipping(
            StringBuilder text,
            Map<String, String> f,
            Map<String, List<PackageView>> packages,
            ReceiverSnapshot receiver) {
        Set<String> carriers = new LinkedHashSet<>();
        Set<String> trackings = new LinkedHashSet<>();
        Instant firstShip = null;
        for (List<PackageView> list : packages.values()) {
            for (PackageView p : list == null ? List.<PackageView>of() : list) {
                if (p.direction() != Direction.OUTBOUND || p.trackingNo() == null) {
                    continue;
                }
                if (p.carrierCode() != null) {
                    carriers.add(p.carrierCode());
                }
                trackings.add(p.trackingNo());
                Instant shipped = p.pickedUpAt() != null ? p.pickedUpAt() : p.outboundAt();
                if (shipped != null && (firstShip == null || shipped.isBefore(firstShip))) {
                    firstShip = shipped;
                }
                appendPackage(text, p, receiver);
            }
        }
        if (trackings.isEmpty()) {
            return false;
        }
        put(f, "shipping_carrier", String.join(", ", carriers));
        put(f, "shipping_tracking_number", String.join(", ", trackings));
        if (firstShip != null) {
            f.put("shipping_date", DAY.format(firstShip));
        }
        return true;
    }

    private static void appendPackage(StringBuilder text, PackageView p, ReceiverSnapshot receiver) {
        text.append("Package ").append(p.trackingNo());
        if (p.carrierCode() != null) {
            text.append(" (").append(p.carrierCode()).append(')');
        }
        text.append(": ").append(p.trackStatus() == null ? p.status() : p.trackStatus());
        if (p.deliveredAt() != null) {
            text.append(", delivered ").append(TIME.format(p.deliveredAt()));
            if (p.deliveredZip() != null) {
                boolean match = receiver != null && zip5(p.deliveredZip()).equals(zip5(receiver.zip()));
                text.append(", delivery ZIP ")
                        .append(zip5(p.deliveredZip()))
                        .append(match ? " matches" : " differs from")
                        .append(" the shipping address");
            }
            text.append(p.signatureObtained() ? ", signature obtained" : "");
            text.append(p.deliveryPhotoAvailable() ? ", carrier delivery photo available" : "");
        }
        if (p.latestEvent() != null) {
            text.append(". Latest scan: ").append(p.latestEvent());
        }
        text.append(".\n");
    }

    /** 客户沟通：按创建时间列出工单摘要；返回买家是否联系过客服（影响退款政策说明）。 */
    private static boolean appendCommunication(StringBuilder text, List<CaseSummaryView> caseList) {
        List<CaseSummaryView> sorted = caseList.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(
                        CaseSummaryView::createdAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (sorted.isEmpty()) {
            text.append("No customer service contact about this order.\n");
            return false;
        }
        text.append("Customer communication:\n");
        for (CaseSummaryView c : sorted) {
            text.append("- ")
                    .append(c.createdAt() == null ? "" : TIME.format(c.createdAt()) + " ")
                    .append(c.caseNo())
                    .append(" [")
                    .append(c.type())
                    .append(", ")
                    .append(c.status())
                    .append("] ")
                    .append(nz(c.subject()))
                    .append('\n');
        }
        return true;
    }

    private static String refundPolicy(boolean contacted, String refundPolicyUrl) {
        String policy = """
                Returns are accepted under the store return policy shown to the customer before purchase; \
                the customer did not request a return or refund through the store before filing this dispute%s""".formatted(contacted ? " other than the contacts listed." : ".");
        return refundPolicyUrl == null ? policy : "%s Policy: %s".formatted(policy, refundPolicyUrl);
    }

    /** 合并：运营已填写的字段保留，只补空字段（overwrite = true 时以汇总结果覆盖同名字段）。返回合并后的草稿与本次填入的字段名。 */
    static Map.Entry<Map<String, String>, List<String>> merge(
            Map<String, String> current, Map<String, String> assembled, boolean overwrite) {
        Map<String, String> out = new LinkedHashMap<>(current == null ? Map.of() : current);
        List<String> filled = new ArrayList<>();
        for (Map.Entry<String, String> e : assembled.entrySet()) {
            String existing = out.get(e.getKey());
            if (overwrite || existing == null || existing.isBlank()) {
                out.put(e.getKey(), e.getValue());
                filled.add(e.getKey());
            }
        }
        return Map.entry(out, filled);
    }

    static String address(ReceiverSnapshot r) {
        List<String> parts = new ArrayList<>();
        for (String s : new String[] {r.line1(), r.line2(), r.city()}) {
            if (s != null && !s.isBlank()) {
                parts.add(s.trim());
            }
        }
        String stateZip = (nz(r.state()) + " " + nz(r.zip())).trim();
        if (!stateZip.isEmpty()) {
            parts.add(stateZip);
        }
        if (r.country() != null && !r.country().isBlank()) {
            parts.add(r.country());
        }
        return String.join(", ", parts);
    }

    private static void put(Map<String, String> f, String key, String v) {
        if (v != null && !v.isBlank()) {
            f.put(key, limit(v.trim()));
        }
    }

    static String zip5(String zip) {
        if (zip == null) {
            return "";
        }
        String z = zip.trim();
        return z.length() > 5 ? z.substring(0, 5) : z;
    }

    private static String limit(String s) {
        return s.length() > TEXT_MAX ? s.substring(0, TEXT_MAX) : s;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
