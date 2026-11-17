package com.yuanyuan.channel.payment.infrastructure.legacy;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.FrontAction;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderView;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.FailReason;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.channel.payment.api.StandardEventType;
import com.yuanyuan.channel.payment.domain.PaymentProvider.ParsedWebhook;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PayPal REST 响应与 webhook 事件的 JSON 映射（迭代 5 切片 5E；支付“PayPal 渠道（一期，直连）”）。金额是带两位小数的字符串，按 BigDecimal 读写，
 * 不经最小货币单位换算。付款人姓名与邮箱一律不读出（只取 payer id 作支付方式身份）。
 *
 * <p>对应关系：PayPal 订单 id = 本地 channel_payment_id；capture id = channel_charge_id（退款、争议、对账都按它关联）；
 * refund id = channel_refund_id；dispute id = channel_dispute_id。
 */
final class PayPalJson {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String PROVIDER = "paypal";

    /** 不处理的事件：订单批准（扣款由我方发起）、资金冲回（PayPal 发起的撤款走争议事件与对账待办）等。 */
    static final Set<String> IGNORED_EVENTS = Set.of("CHECKOUT.ORDER.APPROVED", "PAYMENT.CAPTURE.REVERSED");

    private PayPalJson() {}

    /** 解析 webhook 原文：必须恰好是一个 JSON 对象（尾随内容会被拼进验签请求，造成字段注入），否则抛异常。 */
    static final JsonMapper STRICT = JsonMapper.builder()
            .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    static JsonNode parse(String body) {
        return JSON.readTree(body);
    }

    static JsonNode parseWebhookBody(String body) {
        JsonNode n = STRICT.readTree(body);
        if (n == null || !n.isObject()) {
            throw new IllegalArgumentException("webhook body is not a JSON object");
        }
        return n;
    }

    // ---------- 金额与时间 ----------

    static Money money(JsonNode m) {
        if (m == null || m.isMissingNode() || m.isNull() || text(m, "value") == null) {
            return null;
        }
        String cur = text(m, "currency_code");
        Currency c = cur == null ? Money.USD : Currency.getInstance(cur.toUpperCase(Locale.ROOT));
        return Money.of(new BigDecimal(text(m, "value")).setScale(c.getDefaultFractionDigits()), c);
    }

    /** 请求体里的金额：两位小数字符串。 */
    static String value(Money m) {
        return m.amount()
                .setScale(m.currency().getDefaultFractionDigits(), java.math.RoundingMode.UNNECESSARY)
                .toPlainString();
    }

    private static final DateTimeFormatter COMPACT_OFFSET = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXX");

    /** PayPal 时间：ISO 8601（2026-11-20T10:00:00Z）或 Transaction Search 的 2026-11-20T10:00:00+0000。 */
    static Instant instant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(s, COMPACT_OFFSET).toInstant();
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    // ---------- 订单 ----------

    static JsonNode firstUnit(JsonNode order) {
        return order.path("purchase_units").path(0);
    }

    static JsonNode capture(JsonNode order) {
        return firstUnit(order).path("payments").path("captures").path(0);
    }

    static String approveUrl(JsonNode order) {
        for (JsonNode l : order.path("links")) {
            if ("approve".equals(text(l, "rel")) || "payer-action".equals(text(l, "rel"))) {
                return text(l, "href");
            }
        }
        return null;
    }

    /** 付款人身份：fingerprint = "paypal:" + payer id（与卡指纹分域）；brand = paypal；只取国家，不取姓名与邮箱。 */
    static PaymentMethodPreview payer(JsonNode order) {
        String payerId = text(order.path("payer"), "payer_id");
        if (payerId == null) {
            payerId = text(order.path("payment_source").path("paypal"), "account_id");
        }
        if (payerId == null) {
            return null;
        }
        String country = text(order.path("payer").path("address"), "country_code");
        return new PaymentMethodPreview(
                null, PaymentMethodType.PAYPAL, "paypal:" + payerId, "paypal", null, null, null, country);
    }

    static WalletOrderView walletOrder(JsonNode order) {
        String status = text(order, "status");
        return new WalletOrderView(
                PROVIDER,
                text(order, "id"),
                status,
                "APPROVED".equals(status),
                money(firstUnit(order).path("amount")),
                text(firstUnit(order), "custom_id"),
                "APPROVED".equals(status) ? null : approveUrl(order),
                payer(order));
    }

    /**
     * 订单状态 → 渠道状态：已 capture 看 capture（COMPLETED / 已退款 → SUCCEEDED、PENDING → PROCESSING、DECLINED / FAILED → FAILED）；
     * 未扣款（CREATED / SAVED / APPROVED / PAYER_ACTION_REQUIRED）→ REQUIRES_PAYMENT_METHOD（无进行中的扣款，可作废）；VOIDED → CANCELED。
     */
    static ChannelStatus status(JsonNode order) {
        JsonNode cap = capture(order);
        if (cap.isObject()) {
            return captureStatus(text(cap, "status"));
        }
        String s = text(order, "status");
        if (s == null) {
            return ChannelStatus.PROCESSING;
        }
        return switch (s) {
            case "VOIDED" -> ChannelStatus.CANCELED;
            case "COMPLETED" -> ChannelStatus.PROCESSING; // 已完成却无 capture（AUTHORIZE 预留）：等查询 / 事件
            default -> ChannelStatus.REQUIRES_PAYMENT_METHOD;
        };
    }

    static ChannelStatus captureStatus(String s) {
        if (s == null) {
            return ChannelStatus.PROCESSING;
        }
        return switch (s) {
            case "COMPLETED", "PARTIALLY_REFUNDED", "REFUNDED" -> ChannelStatus.SUCCEEDED;
            case "DECLINED", "FAILED" -> ChannelStatus.FAILED;
            default -> ChannelStatus.PROCESSING; // PENDING
        };
    }

    static ChannelPaymentQueryResult queryResult(JsonNode order) {
        JsonNode cap = capture(order);
        ChannelStatus st = status(order);
        Money amount = money(firstUnit(order).path("amount"));
        String captureId = cap.isObject() ? text(cap, "id") : null;
        Money received = st == ChannelStatus.SUCCEEDED ? money(cap.path("amount")) : null;
        Money fee =
                cap.isObject() ? money(cap.path("seller_receivable_breakdown").path("paypal_fee")) : null;
        String failCode = st == ChannelStatus.FAILED ? "CAPTURE_" + text(cap, "status") : null;
        return new ChannelPaymentQueryResult(
                text(order, "id"),
                st,
                amount,
                received,
                captureId,
                null,
                failCode,
                st == ChannelStatus.FAILED ? FailReason.CARD_DECLINED : null,
                payer(order),
                fee,
                null);
    }

    static ChannelPaymentResult paymentResult(JsonNode order) {
        JsonNode cap = capture(order);
        ChannelStatus st = status(order);
        return new ChannelPaymentResult(
                text(order, "id"),
                st,
                new FrontAction(FrontAction.Type.NONE, null),
                st == ChannelStatus.FAILED ? "CAPTURE_" + text(cap, "status") : null,
                st == ChannelStatus.FAILED ? FailReason.CARD_DECLINED : null);
    }

    // ---------- 错误 ----------

    /** PayPal 错误体的首个 issue（details[0].issue），没有时取 name / error。 */
    static String issue(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode n = parse(body);
            String issue = text(n.path("details").path(0), "issue");
            if (issue != null) {
                return issue;
            }
            return text(n, "name") != null ? text(n, "name") : text(n, "error");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 扣款被拒的 issue → 标准失败原因。 */
    static FailReason failReason(String issue) {
        if (issue == null) {
            return FailReason.UNKNOWN;
        }
        return switch (issue) {
            case "INSTRUMENT_DECLINED", "TRANSACTION_REFUSED", "PAYER_CANNOT_PAY", "CAPTURE_DECLINED" ->
                FailReason.CARD_DECLINED;
            case "PAYER_ACTION_REQUIRED" -> FailReason.AUTH_REQUIRED;
            case "COMPLIANCE_VIOLATION", "PAYEE_BLOCKED_TRANSACTION", "PAYER_ACCOUNT_RESTRICTED" ->
                FailReason.RISK_BLOCKED;
            default -> FailReason.UNKNOWN;
        };
    }

    /** 扣款时的这些 issue 是“买家资金来源不可用”，结果为失败（可换资金来源重新批准），不是渠道错误。 */
    static final Set<String> DECLINE_ISSUES = Set.of(
            "INSTRUMENT_DECLINED",
            "TRANSACTION_REFUSED",
            "PAYER_CANNOT_PAY",
            "PAYER_ACTION_REQUIRED",
            "COMPLIANCE_VIOLATION",
            "PAYEE_BLOCKED_TRANSACTION",
            "PAYER_ACCOUNT_RESTRICTED");

    /** 退款时渠道明确拒绝的 issue：结果为失败（REFUND_TIME_LIMIT_EXCEEDED 为永久失败，转线下退款），不是渠道错误。 */
    static final Set<String> REFUND_REJECT_ISSUES = Set.of(
            "REFUND_TIME_LIMIT_EXCEEDED",
            "REFUND_AMOUNT_EXCEEDED",
            "CAPTURE_NOT_REFUNDABLE",
            "REFUND_NOT_ALLOWED",
            "TRANSACTION_REFUSED",
            "PERMISSION_DENIED_FOR_DONATION_REFUNDS",
            "REFUND_FAILED_INSUFFICIENT_FUNDS",
            "PARTIAL_REFUND_NOT_ALLOWED");

    // ---------- 退款 ----------

    static RefundChannelStatus refundStatus(String s) {
        if (s == null) {
            return RefundChannelStatus.PENDING;
        }
        return switch (s) {
            case "COMPLETED" -> RefundChannelStatus.SUCCEEDED;
            case "FAILED" -> RefundChannelStatus.FAILED;
            case "CANCELLED" -> RefundChannelStatus.CANCELED;
            default -> RefundChannelStatus.PENDING;
        };
    }

    static ChannelRefundResult refundResult(JsonNode r) {
        RefundChannelStatus st = refundStatus(text(r, "status"));
        String reason = text(r.path("status_details"), "reason");
        return new ChannelRefundResult(
                text(r, "id"),
                st,
                money(r.path("amount")),
                st == RefundChannelStatus.FAILED ? (reason == null ? "REFUND_FAILED" : reason) : null);
    }

    /** links 中 rel = up 的最后一段（退款 → capture id、capture → 订单 id）。 */
    static String upId(JsonNode resource) {
        for (JsonNode l : resource.path("links")) {
            if ("up".equals(text(l, "rel"))) {
                String href = text(l, "href");
                if (href != null) {
                    String[] parts = href.split("/");
                    return parts[parts.length - 1];
                }
            }
        }
        return null;
    }

    // ---------- 争议 ----------

    /**
     * PayPal 争议状态归一为支付模块 DisputeRules 认识的词汇（与 Stripe 同口径，payment-core 不认识渠道原文）：
     *
     * <ul>
     *   <li>阶段 INQUIRY（买卖双方协商，未升级为索赔 / 拒付）→ 问询：warning_needs_response / warning_under_review / warning_closed
     *   <li>阶段 CHARGEBACK / PRE_ARBITRATION / ARBITRATION（索赔或发卡行拒付）→ 正式：needs_response / under_review
     *   <li>RESOLVED：卖家胜（RESOLVED_SELLER_FAVOUR / CANCELED_BY_BUYER / DENIED）→ won；买家胜或接受（RESOLVED_BUYER_FAVOUR /
     *       RESOLVED_WITH_PAYOUT / ACCEPTED / 其他）→ lost
     * </ul>
     */
    static String disputeStatus(JsonNode d) {
        String stage = text(d, "dispute_life_cycle_stage");
        String status = text(d, "status");
        boolean inquiry = stage == null || "INQUIRY".equals(stage);
        if ("RESOLVED".equals(status)) {
            if (inquiry) {
                return "warning_closed";
            }
            String outcome = text(d.path("dispute_outcome"), "outcome_code");
            return outcome != null
                            && Set.of("RESOLVED_SELLER_FAVOUR", "CANCELED_BY_BUYER", "DENIED")
                                    .contains(outcome)
                    ? "won"
                    : "lost";
        }
        boolean review = "UNDER_REVIEW".equals(status) || "WAITING_FOR_BUYER_RESPONSE".equals(status);
        if (inquiry) {
            return review ? "warning_under_review" : "warning_needs_response";
        }
        return review ? "under_review" : "needs_response";
    }

    static String disputedCapture(JsonNode d) {
        return text(d.path("disputed_transactions").path(0), "seller_transaction_id");
    }

    static DisputeQueryResult disputeResult(JsonNode d) {
        return new DisputeQueryResult(
                text(d, "dispute_id"),
                disputedCapture(d),
                null,
                disputeStatus(d),
                money(d.path("dispute_amount")),
                text(d, "reason"),
                instant(text(d, "seller_response_due_date")),
                List.of());
    }

    // ---------- webhook 事件 ----------

    /**
     * 事件 → 标准事件。CUSTOMER.DISPUTE.CREATED：正式阶段为 DISPUTE_OPENED、问询为 DISPUTE_UPDATED（只记录）；UPDATED：正式阶段为
     * DISPUTE_FUNDS_WITHDRAWN（PayPal 在索赔 / 拒付阶段冻结争议金额，支付按拒付号幂等记一次 DISPUTE 流水）、问询为 DISPUTE_UPDATED；
     * RESOLVED → DISPUTE_CLOSED。
     */
    static StandardEventType standardType(String type, JsonNode resource) {
        return switch (type) {
            case "PAYMENT.CAPTURE.COMPLETED" -> StandardEventType.PAYMENT_SUCCEEDED;
            case "PAYMENT.CAPTURE.PENDING" -> StandardEventType.PAYMENT_PROCESSING;
            case "PAYMENT.CAPTURE.DECLINED", "PAYMENT.CAPTURE.DENIED" -> StandardEventType.PAYMENT_FAILED;
            case "PAYMENT.CAPTURE.REFUNDED" -> StandardEventType.REFUND_SUCCEEDED;
            case "PAYMENT.REFUND.FAILED", "PAYMENT.REFUND.CANCELLED" -> StandardEventType.REFUND_FAILED;
            case "PAYMENT.REFUND.PENDING" -> StandardEventType.REFUND_UPDATED;
            case "CUSTOMER.DISPUTE.CREATED" ->
                disputeStatus(resource).startsWith("warning_")
                        ? StandardEventType.DISPUTE_UPDATED
                        : StandardEventType.DISPUTE_OPENED;
            case "CUSTOMER.DISPUTE.UPDATED" ->
                disputeStatus(resource).startsWith("warning_")
                        ? StandardEventType.DISPUTE_UPDATED
                        : StandardEventType.DISPUTE_FUNDS_WITHDRAWN;
            case "CUSTOMER.DISPUTE.RESOLVED" -> StandardEventType.DISPUTE_CLOSED;
            default -> null;
        };
    }

    static ParsedWebhook event(JsonNode evt) {
        String id = text(evt, "id");
        String type = text(evt, "event_type");
        if (id == null || type == null) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        JsonNode res = evt.path("resource");
        Instant at = instant(text(evt, "create_time"));
        StandardEventType st = IGNORED_EVENTS.contains(type) || !res.isObject() ? null : standardType(type, res);
        if (st == null) {
            return new ParsedWebhook(id, type, null);
        }
        ChannelEventView view = switch (st) {
            case PAYMENT_SUCCEEDED, PAYMENT_PROCESSING, PAYMENT_FAILED -> {
                String orderId = text(res.path("supplementary_data").path("related_ids"), "order_id");
                yield new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        orderId != null ? orderId : upId(res),
                        text(res, "id"),
                        null,
                        null,
                        null,
                        money(res.path("amount")),
                        money(res.path("seller_receivable_breakdown").path("paypal_fee")),
                        st == StandardEventType.PAYMENT_FAILED ? "CAPTURE_" + text(res, "status") : null,
                        st == StandardEventType.PAYMENT_FAILED ? FailReason.CARD_DECLINED : null,
                        at);
            }
            case REFUND_SUCCEEDED, REFUND_FAILED, REFUND_UPDATED ->
                new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        null,
                        upId(res),
                        text(res, "id"),
                        null,
                        null,
                        money(res.path("amount")),
                        money(res.path("seller_payable_breakdown").path("paypal_fee")),
                        st == StandardEventType.REFUND_FAILED
                                ? (text(res.path("status_details"), "reason") == null
                                        ? "REFUND_FAILED"
                                        : text(res.path("status_details"), "reason"))
                                : null,
                        null,
                        at);
            default ->
                new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        null,
                        disputedCapture(res),
                        null,
                        text(res, "dispute_id"),
                        null,
                        money(res.path("dispute_amount")),
                        null,
                        null,
                        null,
                        at,
                        disputeStatus(res),
                        text(res, "reason"),
                        instant(text(res, "seller_response_due_date")),
                        null,
                        null,
                        List.of());
        };
        return new ParsedWebhook(id, type, view);
    }

    // ---------- 对账（Transaction Search） ----------

    /**
     * 一笔交易明细 → 标准化明细（类型码见 PayPal Transaction Event Codes）：T00xx 收款 → CHARGE；T1107 等退款 → REFUND；
     * T04xx 提现到银行 → PAYOUT；争议冻结 / 释放（T1110 / T1111）与拒付（T12xx）明细不带争议号、无法按拒付号匹配，记 ADJUSTMENT 进待办；其余 ADJUSTMENT。
     * 符号：gross 流入为正；PayPal 的 fee_amount 为负表示平台付出，翻转为“正 = 平台付出”。只返回状态 S（成功）的明细，其余返回空。
     */
    static SettlementLineView settlementLine(JsonNode t) {
        JsonNode info = t.path("transaction_info");
        if (!"S".equals(text(info, "transaction_status"))) {
            return null;
        }
        String code = text(info, "transaction_event_code");
        Money gross = money(info.path("transaction_amount"));
        if (gross == null) {
            return null;
        }
        Money rawFee = money(info.path("fee_amount"));
        Money fee = rawFee == null ? Money.zero(gross.currency()) : rawFee.negate();
        return new SettlementLineView(
                text(info, "transaction_id"),
                text(info, "transaction_id"),
                lineType(code),
                gross,
                fee,
                gross.minus(fee),
                instant(text(info, "transaction_initiation_date")),
                code,
                null);
    }

    static String lineType(String code) {
        if (code == null) {
            return "ADJUSTMENT";
        }
        if (code.startsWith("T00")) {
            return "CHARGE";
        }
        if (Set.of("T1105", "T1106", "T1107", "T1108").contains(code)) {
            return "REFUND";
        }
        if (code.startsWith("T04")) {
            return "PAYOUT";
        }
        return "ADJUSTMENT";
    }

    // ---------- 工具 ----------

    static String text(JsonNode obj, String field) {
        JsonNode n = obj == null ? null : obj.path(field);
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asString();
    }
}
