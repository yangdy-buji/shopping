package com.yuanyuan.plugin.paymentstripe;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.CardChecks;
import com.yuanyuan.spi.payment.DisputeDetails;
import com.yuanyuan.spi.payment.DisputeFunds;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.SettlementLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * （接入包移植自平台 channel-payment 的同名类，平台 SPI 计划 M5；映射逐项不变。）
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

    static PaymentStatus status(String s) {
        if (s == null) {
            return PaymentStatus.PROCESSING;
        }
        return switch (s) {
            case "requires_payment_method", "requires_confirmation" -> PaymentStatus.REQUIRES_PAYMENT_METHOD;
            case "requires_action" -> PaymentStatus.REQUIRES_ACTION;
            case "processing", "requires_capture" -> PaymentStatus.PROCESSING;
            case "succeeded" -> PaymentStatus.SUCCEEDED;
            case "canceled" -> PaymentStatus.CANCELED;
            default -> PaymentStatus.PROCESSING;
        };
    }

    /** 回到“待提供支付方式”且带 last_payment_error 即本次确认失败（PaymentIntent 可换卡再确认）。 */
    static PaymentStatus effectiveStatus(JsonNode pi) {
        PaymentStatus s = status(text(pi, "status"));
        if (s == PaymentStatus.REQUIRES_PAYMENT_METHOD && hasObject(pi, "last_payment_error")) {
            return PaymentStatus.FAILED;
        }
        return s;
    }

    static PaymentOutcome paymentResult(JsonNode pi) {
        PaymentStatus s = effectiveStatus(pi);
        String secret = text(pi, "client_secret");
        FrontAction fa = secret == null
                ? new FrontAction(FrontAction.Type.NONE, null)
                : new FrontAction(FrontAction.Type.CLIENT_SECRET, secret);
        String code = s == PaymentStatus.FAILED ? failCode(pi.path("last_payment_error")) : null;
        return PaymentOutcome.of(
                s,
                text(pi, "id"),
                fa,
                code,
                s == PaymentStatus.FAILED ? failReason(pi.path("last_payment_error")) : null);
    }

    static PaymentDetails queryResult(JsonNode pi) {
        PaymentStatus s = effectiveStatus(pi);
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
        MethodPreview pm = null;
        JsonNode pmNode = pi.path("payment_method");
        if (pmNode.isObject()) {
            pm = preview(pmNode, text(pmNode, "id"));
        }
        return new PaymentDetails(
                text(pi, "id"),
                s,
                money(pi, "amount"),
                money(pi, "amount_received"),
                chargeId,
                balanceTxn,
                s == PaymentStatus.FAILED ? failCode(err) : null,
                s == PaymentStatus.FAILED ? failReason(err) : null,
                pm,
                fee,
                idOf(pi.path("customer")),
                charge.isObject() ? cardChecks(charge) : null);
    }

    // ---------- 卡校验（AVS / CVC / 3DS，变更 iteration-5 #805） ----------

    /**
     * 扣款（Charge）上的卡校验：payment_method_details.card.checks、card.three_d_secure 与 outcome 的风险等级。不是卡（或没有 card 详情）
     * 时为空。Stripe 不给责任转移字段，按 3DS result 推导：authenticated / attempt_acknowledged 为转移。
     */
    static CardChecks cardChecks(JsonNode charge) {
        JsonNode card = charge.path("payment_method_details").path("card");
        if (!card.isObject()) {
            return null;
        }
        JsonNode checks = card.path("checks");
        String line1 = text(checks, "address_line1_check");
        String postal = text(checks, "address_postal_code_check");
        String cvc = text(checks, "cvc_check");
        CardChecks.Check lineCheck = check(line1);
        CardChecks.Check postalCheck = check(postal);
        List<String> avsRaw = new ArrayList<>();
        if (line1 != null) {
            avsRaw.add("line1=" + line1);
        }
        if (postal != null) {
            avsRaw.add("postal=" + postal);
        }
        JsonNode tds = card.path("three_d_secure");
        CardChecks.ThreeDs threeDs;
        Boolean shift;
        String version = null;
        String tdsRaw = null;
        if (tds.isObject()) {
            String result = text(tds, "result");
            threeDs = threeDs(result);
            shift = "authenticated".equals(result) || "attempt_acknowledged".equals(result);
            version = text(tds, "version");
            List<String> raw = new ArrayList<>();
            addRaw(raw, "result", result);
            addRaw(raw, "reason", text(tds, "result_reason"));
            addRaw(raw, "flow", text(tds, "authentication_flow"));
            addRaw(raw, "eci", text(tds, "electronic_commerce_indicator"));
            tdsRaw = raw.isEmpty() ? null : String.join(";", raw);
        } else {
            threeDs = CardChecks.ThreeDs.NOT_PERFORMED;
            shift = Boolean.FALSE;
        }
        JsonNode outcome = charge.path("outcome");
        return new CardChecks(
                CardChecks.combine(lineCheck, postalCheck),
                lineCheck,
                postalCheck,
                avsRaw.isEmpty() ? null : String.join(";", avsRaw),
                check(cvc),
                cvc,
                threeDs,
                shift,
                version,
                tdsRaw,
                text(outcome, "risk_level"),
                intOrNull(outcome, "risk_score"));
    }

    /** checks 的取值 pass / fail / unavailable / unchecked；为空（未提供该项数据）记 UNCHECKED。 */
    static CardChecks.Check check(String v) {
        if (v == null) {
            return CardChecks.Check.UNCHECKED;
        }
        return switch (v) {
            case "pass" -> CardChecks.Check.MATCH;
            case "fail" -> CardChecks.Check.NO_MATCH;
            case "unavailable" -> CardChecks.Check.UNAVAILABLE;
            default -> CardChecks.Check.UNCHECKED;
        };
    }

    /** three_d_secure.result：authenticated / attempt_acknowledged / failed / processing_error / exempted / not_supported。 */
    static CardChecks.ThreeDs threeDs(String result) {
        if (result == null) {
            return CardChecks.ThreeDs.NOT_PERFORMED;
        }
        return switch (result) {
            case "authenticated" -> CardChecks.ThreeDs.AUTHENTICATED;
            case "attempt_acknowledged" -> CardChecks.ThreeDs.ATTEMPTED;
            case "failed", "processing_error" -> CardChecks.ThreeDs.FAILED;
            default -> CardChecks.ThreeDs.NOT_PERFORMED;
        };
    }

    private static void addRaw(List<String> raw, String key, String v) {
        if (v != null) {
            raw.add(key + "=" + v);
        }
    }

    // ---------- 余额交易（日对账，切片 P A18） ----------

    /**
     * Balance Transaction → 标准化结算明细。类型按 reporting_category（缺失时按 type）：charge / payment → CHARGE；refund / payment_refund → REFUND；
     * dispute / dispute_reversal → DISPUTE；payout → PAYOUT；其余（refund_failure、stripe_fee、调整等）→ ADJUSTMENT。
     * channelRef 取 source（charge / refund / dispute / payout ID），没有 source 时用余额交易 ID。
     */
    static SettlementLine settlementLine(JsonNode bt) {
        String id = text(bt, "id");
        String category = text(bt, "reporting_category");
        String type = text(bt, "type");
        String key = category != null ? category : type;
        String std = switch (key == null ? "" : key) {
            case "charge", "payment" -> "CHARGE";
            case "refund", "payment_refund" -> "REFUND";
            case "dispute", "dispute_reversal" -> "DISPUTE";
            case "payout" -> "PAYOUT";
            case "transfer", "transfer_reversal" -> "SELLER_TRANSFER";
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
        return new SettlementLine(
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

    static MethodPreview confirmationTokenPreview(JsonNode token) {
        JsonNode p = token.path("payment_method_preview");
        if (!p.isObject()) {
            throw SpiException.invalidRequest(
                    PaymentReasons.TOKEN_INVALID, "stripe payment method preview unavailable");
        }
        return preview(p, null);
    }

    /** 卡与钱包（Apple Pay / Google Pay 走 card，wallet.type 区分）取卡指纹；不含完整卡号。 */
    static MethodPreview preview(JsonNode p, String paymentMethodId) {
        String type = text(p, "type");
        if ("card".equals(type)) {
            JsonNode card = p.path("card");
            String wallet = text(card.path("wallet"), "type");
            MethodType method = "apple_pay".equals(wallet)
                    ? MethodType.APPLE_PAY
                    : "google_pay".equals(wallet) ? MethodType.GOOGLE_PAY : MethodType.CARD;
            return new MethodPreview(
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
            return new MethodPreview(
                    paymentMethodId,
                    MethodType.US_BANK_ACCOUNT,
                    text(bank, "fingerprint"),
                    text(bank, "bank_name"),
                    text(bank, "last4"),
                    null,
                    null,
                    "US");
        }
        // 一期只开放卡与钱包（payment_method_types 只含 card）；其他类型视为令牌不可用
        throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "stripe payment method preview unavailable");
    }

    // ---------- 退款 ----------

    static RefundStatus refundStatus(String s) {
        if (s == null) {
            return RefundStatus.PENDING;
        }
        return switch (s) {
            case "succeeded" -> RefundStatus.SUCCEEDED;
            case "failed" -> RefundStatus.FAILED;
            case "canceled" -> RefundStatus.CANCELED;
            default -> RefundStatus.PENDING;
        };
    }

    static RefundOutcome refundResult(JsonNode r) {
        return RefundOutcome.of(
                refundStatus(text(r, "status")), text(r, "id"), money(r, "amount"), text(r, "failure_reason"));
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
            throw SpiException.invalidRequest(
                    PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "stripe event without id or type");
        }
        JsonNode obj = evt.path("data").path("object");
        Instant at = evt.path("created").isNumber()
                ? Instant.ofEpochSecond(evt.path("created").asLong())
                : null;
        EventType st = standardType(type, obj);
        if (st == null || !obj.isObject()) {
            return new ParsedWebhook(id, type, null);
        }
        PaymentEvent view = switch (st) {
            case PAYMENT_PROCESSING, PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_CANCELED ->
                paymentIntentEvent(id, st, type, obj, at);
            case REFUND_SUCCEEDED, REFUND_FAILED, REFUND_UPDATED -> refundEvent(id, st, type, obj, at);
            case DISPUTE_OPENED, DISPUTE_UPDATED, DISPUTE_FUNDS_WITHDRAWN, DISPUTE_FUNDS_REINSTATED, DISPUTE_CLOSED ->
                disputeEvent(id, st, type, obj, at);
            case EARLY_FRAUD_WARNING -> earlyFraudWarningEvent(id, st, type, obj, at);
            case PAYMENT_METHOD_UPDATED ->
                new PaymentEvent(id, st, type, null, null, null, null, null, null, null, null, null, at);
        };
        return new ParsedWebhook(id, type, view);
    }

    /** 支付意图事件（处理中、成功、失败、取消）：成功取实收金额，失败带失败码与原因。 */
    private static PaymentEvent paymentIntentEvent(String id, EventType st, String type, JsonNode obj, Instant at) {
        JsonNode err = obj.path("last_payment_error");
        Money amount = st == EventType.PAYMENT_SUCCEEDED ? money(obj, "amount_received") : money(obj, "amount");
        return new PaymentEvent(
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
                st == EventType.PAYMENT_FAILED ? failCode(err) : null,
                st == EventType.PAYMENT_FAILED ? failReason(err) : null,
                at);
    }

    /** 退款事件：退款 id、余额交易、退款金额与失败原因。 */
    private static PaymentEvent refundEvent(String id, EventType st, String type, JsonNode obj, Instant at) {
        return new PaymentEvent(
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
    }

    /** 拒付事件：拒付 id、状态、原因、举证截止与拒付余额交易。 */
    private static PaymentEvent disputeEvent(String id, EventType st, String type, JsonNode obj, Instant at) {
        return new PaymentEvent(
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
    }

    /** 早期欺诈预警：预警 id 与欺诈类型。 */
    private static PaymentEvent earlyFraudWarningEvent(String id, EventType st, String type, JsonNode obj, Instant at) {
        return new PaymentEvent(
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
    }

    // ---------- 拒付 ----------

    static Instant evidenceDueBy(JsonNode dispute) {
        JsonNode due = dispute.path("evidence_details").path("due_by");
        return due.isNumber() ? Instant.ofEpochSecond(due.asLong()) : null;
    }

    /** 拒付的余额交易（扣款、返还与拒付费）；未展开（只有 id）的项金额未知，跳过。 */
    static List<DisputeFunds> disputeFunds(JsonNode dispute) {
        List<DisputeFunds> out = new ArrayList<>();
        for (JsonNode bt : dispute.path("balance_transactions")) {
            if (!bt.isObject() || text(bt, "id") == null || !bt.path("amount").isNumber()) {
                continue;
            }
            String cur = text(bt, "currency") != null ? text(bt, "currency") : text(dispute, "currency");
            long fee = bt.path("fee").isNumber() ? bt.path("fee").asLong() : 0L;
            out.add(new DisputeFunds(text(bt, "id"), signed(bt.path("amount").asLong(), cur), signed(fee, cur)));
        }
        return out;
    }

    /** 带符号的最小单位金额（拒付余额交易：负 = 扣款、正 = 返还）。 */
    private static Money signed(long minor, String currency) {
        return fromMinor(minor, currency);
    }

    static DisputeDetails disputeResult(JsonNode d) {
        return new DisputeDetails(
                text(d, "id"),
                idOf(d.path("charge")),
                idOf(d.path("payment_intent")),
                text(d, "status"),
                money(d, "amount"),
                text(d, "reason"),
                evidenceDueBy(d),
                disputeFunds(d));
    }

    static EventType standardType(String type, JsonNode obj) {
        return switch (type) {
            case "payment_intent.processing", "payment_intent.requires_action" -> EventType.PAYMENT_PROCESSING;
            case "payment_intent.succeeded" -> EventType.PAYMENT_SUCCEEDED;
            case "payment_intent.payment_failed" -> EventType.PAYMENT_FAILED;
            case "payment_intent.canceled" -> EventType.PAYMENT_CANCELED;
            case "refund.created", "refund.updated", "refund.failed", "charge.refund.updated" ->
                switch (refundStatus(text(obj, "status"))) {
                    case SUCCEEDED -> EventType.REFUND_SUCCEEDED;
                    case FAILED, CANCELED -> EventType.REFUND_FAILED;
                    case PENDING -> "refund.failed".equals(type) ? EventType.REFUND_FAILED : EventType.REFUND_UPDATED;
                };
            case "charge.dispute.created" -> EventType.DISPUTE_OPENED;
            case "charge.dispute.updated" -> EventType.DISPUTE_UPDATED;
            case "charge.dispute.funds_withdrawn" -> EventType.DISPUTE_FUNDS_WITHDRAWN;
            case "charge.dispute.funds_reinstated" -> EventType.DISPUTE_FUNDS_REINSTATED;
            case "charge.dispute.closed" -> EventType.DISPUTE_CLOSED;
            case "radar.early_fraud_warning.created" -> EventType.EARLY_FRAUD_WARNING;
            case "payment_method.automatically_updated" -> EventType.PAYMENT_METHOD_UPDATED;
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
