package com.yuanyuan.channel.payment.infrastructure.legacy;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeFundsView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.FrontAction;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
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
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe 响应与事件的 JSON 映射（支付“Stripe 对接映射”）。只读原始 JSON，不依赖 SDK 模型：webhook 事件的 api_version 与 SDK 不一致时
 * SDK 的反序列化会静默返回空，按字段读取更稳。金额只在这里换算最小货币单位。
 */
final class StripeJson {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String PROVIDER = "stripe";

    private StripeJson() {}

    static JsonNode parse(String body) {
        return JSON.readTree(body);
    }

    // ---------- 金额 ----------

    static long toMinor(Money m) {
        return m.amount()
                .movePointRight(m.currency().getDefaultFractionDigits())
                .longValueExact();
    }

    static Money fromMinor(long minor, String currency) {
        Currency c = currency == null || currency.isBlank()
                ? Money.USD
                : Currency.getInstance(currency.toUpperCase(Locale.ROOT));
        return Money.of(BigDecimal.valueOf(minor).movePointLeft(c.getDefaultFractionDigits()), c);
    }

    static Money money(JsonNode obj, String field) {
        JsonNode n = obj.path(field);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        return fromMinor(n.asLong(), text(obj, "currency"));
    }

    // ---------- PaymentIntent ----------

    static ChannelStatus status(String s) {
        if (s == null) {
            return ChannelStatus.PROCESSING;
        }
        return switch (s) {
            case "requires_payment_method", "requires_confirmation" -> ChannelStatus.REQUIRES_PAYMENT_METHOD;
            case "requires_action" -> ChannelStatus.REQUIRES_ACTION;
            case "processing", "requires_capture" -> ChannelStatus.PROCESSING;
            case "succeeded" -> ChannelStatus.SUCCEEDED;
            case "canceled" -> ChannelStatus.CANCELED;
            default -> ChannelStatus.PROCESSING;
        };
    }

    /** 回到“待提供支付方式”且带 last_payment_error 即本次确认失败（PaymentIntent 可换卡再确认）。 */
    static ChannelStatus effectiveStatus(JsonNode pi) {
        ChannelStatus s = status(text(pi, "status"));
        if (s == ChannelStatus.REQUIRES_PAYMENT_METHOD && hasObject(pi, "last_payment_error")) {
            return ChannelStatus.FAILED;
        }
        return s;
    }

    static ChannelPaymentResult paymentResult(JsonNode pi) {
        ChannelStatus s = effectiveStatus(pi);
        String secret = text(pi, "client_secret");
        FrontAction fa = secret == null
                ? new FrontAction(FrontAction.Type.NONE, null)
                : new FrontAction(FrontAction.Type.CLIENT_SECRET, secret);
        String code = s == ChannelStatus.FAILED ? failCode(pi.path("last_payment_error")) : null;
        return new ChannelPaymentResult(
                text(pi, "id"),
                s,
                fa,
                code,
                s == ChannelStatus.FAILED ? failReason(pi.path("last_payment_error")) : null);
    }

    static ChannelPaymentQueryResult queryResult(JsonNode pi) {
        ChannelStatus s = effectiveStatus(pi);
        JsonNode charge = pi.path("latest_charge");
        String chargeId = charge.isObject() ? text(charge, "id") : textOrNull(charge);
        String balanceTxn = null;
        if (charge.isObject()) {
            JsonNode bt = charge.path("balance_transaction");
            balanceTxn = bt.isObject() ? text(bt, "id") : textOrNull(bt);
        }
        Money fee = null;
        if (charge.isObject() && charge.path("balance_transaction").isObject()) {
            // 收款手续费（queryPayment 展开 latest_charge.balance_transaction 时有；切片 P A18）
            fee = money(charge.path("balance_transaction"), "fee");
        }
        JsonNode err = pi.path("last_payment_error");
        PaymentMethodPreview pm = null;
        JsonNode pmNode = pi.path("payment_method");
        if (pmNode.isObject()) {
            pm = preview(pmNode, text(pmNode, "id"));
        }
        return new ChannelPaymentQueryResult(
                text(pi, "id"),
                s,
                money(pi, "amount"),
                money(pi, "amount_received"),
                chargeId,
                balanceTxn,
                s == ChannelStatus.FAILED ? failCode(err) : null,
                s == ChannelStatus.FAILED ? failReason(err) : null,
                pm,
                fee,
                idOf(pi.path("customer")));
    }

    // ---------- 余额交易（日对账，切片 P A18） ----------

    /**
     * Balance Transaction → 标准化结算明细。类型按 reporting_category（缺失时按 type）：charge / payment → CHARGE；refund / payment_refund → REFUND；
     * dispute / dispute_reversal → DISPUTE；payout → PAYOUT；其余（refund_failure、stripe_fee、调整等）→ ADJUSTMENT。
     * channelRef 取 source（charge / refund / dispute / payout ID），没有 source 时用余额交易 ID。
     */
    static SettlementLineView settlementLine(JsonNode bt) {
        String id = text(bt, "id");
        String category = text(bt, "reporting_category");
        String type = text(bt, "type");
        String key = category != null ? category : type;
        String std = switch (key == null ? "" : key) {
            case "charge", "payment" -> "CHARGE";
            case "refund", "payment_refund" -> "REFUND";
            case "dispute", "dispute_reversal" -> "DISPUTE";
            case "payout" -> "PAYOUT";
            default -> "ADJUSTMENT";
        };
        String cur = text(bt, "currency");
        long amount = bt.path("amount").asLong(0L);
        long fee = bt.path("fee").asLong(0L);
        long net = bt.path("net").isNumber() ? bt.path("net").asLong() : amount - fee;
        JsonNode src = bt.path("source");
        String source = idOf(src);
        String paymentIntent = src.isObject() ? idOf(src.path("payment_intent")) : null;
        long created = bt.path("created").asLong(0L);
        return new SettlementLineView(
                source != null ? source : id,
                id,
                std,
                signed(amount, cur),
                signed(fee, cur),
                signed(net, cur),
                Instant.ofEpochSecond(created),
                key,
                paymentIntent);
    }

    // ---------- 支付方式预览（ConfirmationToken.payment_method_preview 或 PaymentMethod） ----------

    static PaymentMethodPreview confirmationTokenPreview(JsonNode token) {
        JsonNode p = token.path("payment_method_preview");
        if (!p.isObject()) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID);
        }
        return preview(p, null);
    }

    /** 卡与钱包（Apple Pay / Google Pay 走 card，wallet.type 区分）取卡指纹；不含完整卡号。 */
    static PaymentMethodPreview preview(JsonNode p, String paymentMethodId) {
        String type = text(p, "type");
        if ("card".equals(type)) {
            JsonNode card = p.path("card");
            String wallet = text(card.path("wallet"), "type");
            PaymentMethodType method = "apple_pay".equals(wallet)
                    ? PaymentMethodType.APPLE_PAY
                    : "google_pay".equals(wallet) ? PaymentMethodType.GOOGLE_PAY : PaymentMethodType.CARD;
            return new PaymentMethodPreview(
                    paymentMethodId,
                    method,
                    text(card, "fingerprint"),
                    text(card, "brand"),
                    text(card, "last4"),
                    intOrNull(card, "exp_month"),
                    intOrNull(card, "exp_year"),
                    text(card, "country"));
        }
        if ("us_bank_account".equals(type)) {
            JsonNode bank = p.path("us_bank_account");
            return new PaymentMethodPreview(
                    paymentMethodId,
                    PaymentMethodType.US_BANK_ACCOUNT,
                    text(bank, "fingerprint"),
                    text(bank, "bank_name"),
                    text(bank, "last4"),
                    null,
                    null,
                    "US");
        }
        // 一期只开放卡与钱包（payment_method_types 只含 card）；其他类型视为令牌不可用
        throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID);
    }

    // ---------- 退款 ----------

    static RefundChannelStatus refundStatus(String s) {
        if (s == null) {
            return RefundChannelStatus.PENDING;
        }
        return switch (s) {
            case "succeeded" -> RefundChannelStatus.SUCCEEDED;
            case "failed" -> RefundChannelStatus.FAILED;
            case "canceled" -> RefundChannelStatus.CANCELED;
            default -> RefundChannelStatus.PENDING;
        };
    }

    static ChannelRefundResult refundResult(JsonNode r) {
        return new ChannelRefundResult(
                text(r, "id"), refundStatus(text(r, "status")), money(r, "amount"), text(r, "failure_reason"));
    }

    // ---------- 失败原因 ----------

    static String failCode(JsonNode err) {
        if (!err.isObject()) {
            return null;
        }
        String c = text(err, "decline_code");
        if (c == null) {
            c = text(err, "code");
        }
        return c == null ? text(err, "type") : c;
    }

    static FailReason failReason(JsonNode err) {
        if (!err.isObject()) {
            return null;
        }
        FailReason r = failReason(text(err, "decline_code"));
        if (r == FailReason.UNKNOWN) {
            r = failReason(text(err, "code"));
        }
        if (r == FailReason.UNKNOWN && "card_error".equals(text(err, "type"))) {
            return FailReason.CARD_DECLINED;
        }
        if (r == FailReason.UNKNOWN && text(err, "type") != null && !"card_error".equals(text(err, "type"))) {
            return FailReason.CHANNEL_ERROR;
        }
        return r;
    }

    static FailReason failReason(String code) {
        if (code == null) {
            return FailReason.UNKNOWN;
        }
        return switch (code) {
            case "insufficient_funds" -> FailReason.INSUFFICIENT_FUNDS;
            case "expired_card" -> FailReason.EXPIRED_CARD;
            case "authentication_required" -> FailReason.AUTH_REQUIRED;
            case "payment_intent_authentication_failure", "authentication_failure" -> FailReason.AUTH_FAILED;
            case "fraudulent", "stolen_card", "lost_card", "pickup_card", "merchant_blacklist", "highest_risk_level" ->
                FailReason.RISK_BLOCKED;
            case "card_declined",
                    "generic_decline",
                    "do_not_honor",
                    "incorrect_cvc",
                    "incorrect_zip",
                    "incorrect_number",
                    "invalid_cvc",
                    "invalid_expiry_year",
                    "card_not_supported",
                    "card_velocity_exceeded",
                    "transaction_not_allowed" -> FailReason.CARD_DECLINED;
            case "processing_error", "api_error", "rate_limit" -> FailReason.CHANNEL_ERROR;
            default -> FailReason.UNKNOWN;
        };
    }

    // ---------- 事件 ----------

    /** 事件 JSON → 标准化事件；不关心的类型 event 为空。webhook 与 listEvents 共用。 */
    static ParsedWebhook event(JsonNode evt) {
        String id = text(evt, "id");
        String type = text(evt, "type");
        if (id == null || type == null) {
            throw new BizException(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID);
        }
        JsonNode obj = evt.path("data").path("object");
        Instant at = evt.path("created").isNumber()
                ? Instant.ofEpochSecond(evt.path("created").asLong())
                : null;
        StandardEventType st = standardType(type, obj);
        if (st == null || !obj.isObject()) {
            return new ParsedWebhook(id, type, null);
        }
        ChannelEventView view = switch (st) {
            case PAYMENT_PROCESSING, PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_CANCELED -> {
                JsonNode err = obj.path("last_payment_error");
                Money amount = st == StandardEventType.PAYMENT_SUCCEEDED
                        ? money(obj, "amount_received")
                        : money(obj, "amount");
                yield new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        text(obj, "id"),
                        idOf(obj.path("latest_charge")),
                        null,
                        null,
                        null,
                        amount,
                        null,
                        st == StandardEventType.PAYMENT_FAILED ? failCode(err) : null,
                        st == StandardEventType.PAYMENT_FAILED ? failReason(err) : null,
                        at);
            }
            case REFUND_SUCCEEDED, REFUND_FAILED, REFUND_UPDATED ->
                new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        idOf(obj.path("payment_intent")),
                        idOf(obj.path("charge")),
                        text(obj, "id"),
                        null,
                        idOf(obj.path("balance_transaction")),
                        money(obj, "amount"),
                        null,
                        text(obj, "failure_reason"),
                        null,
                        at);
            case DISPUTE_OPENED, DISPUTE_UPDATED, DISPUTE_FUNDS_WITHDRAWN, DISPUTE_FUNDS_REINSTATED, DISPUTE_CLOSED ->
                new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        idOf(obj.path("payment_intent")),
                        idOf(obj.path("charge")),
                        null,
                        text(obj, "id"),
                        null,
                        money(obj, "amount"),
                        null,
                        null,
                        null,
                        at,
                        text(obj, "status"),
                        text(obj, "reason"),
                        evidenceDueBy(obj),
                        null,
                        null,
                        disputeFunds(obj));
            case EARLY_FRAUD_WARNING ->
                new ChannelEventView(
                        PROVIDER,
                        id,
                        st,
                        type,
                        idOf(obj.path("payment_intent")),
                        idOf(obj.path("charge")),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        at,
                        null,
                        null,
                        null,
                        text(obj, "id"),
                        text(obj, "fraud_type"),
                        List.of());
            case PAYMENT_METHOD_UPDATED ->
                new ChannelEventView(PROVIDER, id, st, type, null, null, null, null, null, null, null, null, null, at);
        };
        return new ParsedWebhook(id, type, view);
    }

    // ---------- 拒付 ----------

    static Instant evidenceDueBy(JsonNode dispute) {
        JsonNode due = dispute.path("evidence_details").path("due_by");
        return due.isNumber() ? Instant.ofEpochSecond(due.asLong()) : null;
    }

    /** 拒付的余额交易（扣款、返还与拒付费）；未展开（只有 id）的项金额未知，跳过。 */
    static List<DisputeFundsView> disputeFunds(JsonNode dispute) {
        List<DisputeFundsView> out = new ArrayList<>();
        for (JsonNode bt : dispute.path("balance_transactions")) {
            if (!bt.isObject() || text(bt, "id") == null || !bt.path("amount").isNumber()) {
                continue;
            }
            String cur = text(bt, "currency") != null ? text(bt, "currency") : text(dispute, "currency");
            long fee = bt.path("fee").isNumber() ? bt.path("fee").asLong() : 0L;
            out.add(new DisputeFundsView(
                    text(bt, "id"), signed(bt.path("amount").asLong(), cur), signed(fee, cur)));
        }
        return out;
    }

    /** 带符号的最小单位金额（拒付余额交易：负 = 扣款、正 = 返还）。 */
    private static Money signed(long minor, String currency) {
        return fromMinor(minor, currency);
    }

    static DisputeQueryResult disputeResult(JsonNode d) {
        return new DisputeQueryResult(
                text(d, "id"),
                idOf(d.path("charge")),
                idOf(d.path("payment_intent")),
                text(d, "status"),
                money(d, "amount"),
                text(d, "reason"),
                evidenceDueBy(d),
                disputeFunds(d));
    }

    static StandardEventType standardType(String type, JsonNode obj) {
        return switch (type) {
            case "payment_intent.processing", "payment_intent.requires_action" -> StandardEventType.PAYMENT_PROCESSING;
            case "payment_intent.succeeded" -> StandardEventType.PAYMENT_SUCCEEDED;
            case "payment_intent.payment_failed" -> StandardEventType.PAYMENT_FAILED;
            case "payment_intent.canceled" -> StandardEventType.PAYMENT_CANCELED;
            case "refund.created", "refund.updated", "refund.failed", "charge.refund.updated" ->
                switch (refundStatus(text(obj, "status"))) {
                    case SUCCEEDED -> StandardEventType.REFUND_SUCCEEDED;
                    case FAILED, CANCELED -> StandardEventType.REFUND_FAILED;
                    case PENDING ->
                        "refund.failed".equals(type)
                                ? StandardEventType.REFUND_FAILED
                                : StandardEventType.REFUND_UPDATED;
                };
            case "charge.dispute.created" -> StandardEventType.DISPUTE_OPENED;
            case "charge.dispute.updated" -> StandardEventType.DISPUTE_UPDATED;
            case "charge.dispute.funds_withdrawn" -> StandardEventType.DISPUTE_FUNDS_WITHDRAWN;
            case "charge.dispute.funds_reinstated" -> StandardEventType.DISPUTE_FUNDS_REINSTATED;
            case "charge.dispute.closed" -> StandardEventType.DISPUTE_CLOSED;
            case "radar.early_fraud_warning.created" -> StandardEventType.EARLY_FRAUD_WARNING;
            case "payment_method.automatically_updated" -> StandardEventType.PAYMENT_METHOD_UPDATED;
            default -> null;
        };
    }

    // ---------- 工具 ----------

    static String text(JsonNode obj, String field) {
        return textOrNull(obj.path(field));
    }

    static String textOrNull(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull() || n.isObject() || n.isArray()) {
            return null;
        }
        String s = n.asString();
        return s.isEmpty() ? null : s;
    }

    /** 可展开字段：字符串 id 或带 id 的对象。 */
    static String idOf(JsonNode n) {
        return n.isObject() ? text(n, "id") : textOrNull(n);
    }

    static boolean hasObject(JsonNode obj, String field) {
        return obj.path(field).isObject();
    }

    static Integer intOrNull(JsonNode obj, String field) {
        JsonNode n = obj.path(field);
        return n.isNumber() ? n.asInt() : null;
    }
}
