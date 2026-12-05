package com.yuanyuan.plugin.paymentpaypal;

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
import com.yuanyuan.spi.payment.WalletOrder;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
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
    static MethodPreview payer(JsonNode order) {
        String payerId = text(order.path("payer"), "payer_id");
        if (payerId == null) {
            payerId = text(order.path("payment_source").path("paypal"), "account_id");
        }
        if (payerId == null) {
            return null;
        }
        String country = text(order.path("payer").path("address"), "country_code");
        return new MethodPreview(null, MethodType.PAYPAL, "paypal:" + payerId, "paypal", null, null, null, country);
    }

    static WalletOrder walletOrder(JsonNode order) {
        String status = text(order, "status");
        return new WalletOrder(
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
    static PaymentStatus status(JsonNode order) {
        JsonNode cap = capture(order);
        if (cap.isObject()) {
            return captureStatus(text(cap, "status"));
        }
        String s = text(order, "status");
        if (s == null) {
            return PaymentStatus.PROCESSING;
        }
        return switch (s) {
            case "VOIDED" -> PaymentStatus.CANCELED;
            case "COMPLETED" -> PaymentStatus.PROCESSING; // 已完成却无 capture（AUTHORIZE 预留）：等查询 / 事件
            default -> PaymentStatus.REQUIRES_PAYMENT_METHOD;
        };
    }

    static PaymentStatus captureStatus(String s) {
        if (s == null) {
            return PaymentStatus.PROCESSING;
        }
        return switch (s) {
            case "COMPLETED", "PARTIALLY_REFUNDED", "REFUNDED" -> PaymentStatus.SUCCEEDED;
            case "DECLINED", "FAILED" -> PaymentStatus.FAILED;
            default -> PaymentStatus.PROCESSING; // PENDING
        };
    }

    static PaymentDetails queryResult(JsonNode order) {
        JsonNode cap = capture(order);
        PaymentStatus st = status(order);
        Money amount = money(firstUnit(order).path("amount"));
        String captureId = cap.isObject() ? text(cap, "id") : null;
        Money received = st == PaymentStatus.SUCCEEDED ? money(cap.path("amount")) : null;
        Money fee =
                cap.isObject() ? money(cap.path("seller_receivable_breakdown").path("paypal_fee")) : null;
        String failCode = st == PaymentStatus.FAILED ? "CAPTURE_" + text(cap, "status") : null;
        return new PaymentDetails(
                text(order, "id"),
                st,
                amount,
                received,
                captureId,
                null,
                failCode,
                st == PaymentStatus.FAILED ? FailReason.CARD_DECLINED : null,
                payer(order),
                fee,
                null,
                cardChecks(order));
    }

    // ---------- 卡校验（AVS / CVC / 3DS，变更 iteration-5 #805） ----------

    /**
     * 卡付款（Advanced Card / 卡作为付款来源）的校验：capture.processor_response.{avs_code, cvv_code} 与
     * payment_source.card.authentication_result（liability_shift、three_d_secure）。PayPal 钱包付款两者都没有，返回空。
     * 责任转移：YES 为是、NO 为否，POSSIBLE / UNKNOWN（扣款前的预判）不下结论，只留原文。
     */
    static CardChecks cardChecks(JsonNode order) {
        JsonNode pr = capture(order).path("processor_response");
        JsonNode auth = order.path("payment_source").path("card").path("authentication_result");
        if (!pr.isObject() && !auth.isObject()) {
            return null;
        }
        String avsCode = pr.isObject() ? text(pr, "avs_code") : null;
        String cvvCode = pr.isObject() ? text(pr, "cvv_code") : null;
        CardChecks.Check[] avs = avs(avsCode);
        CardChecks.ThreeDs threeDs = null;
        Boolean shift = null;
        String tdsRaw = null;
        if (auth.isObject()) {
            String ls = text(auth, "liability_shift");
            JsonNode tds = auth.path("three_d_secure");
            String status = text(tds, "authentication_status");
            threeDs = threeDs(status);
            shift = "YES".equals(ls) ? Boolean.TRUE : "NO".equals(ls) ? Boolean.FALSE : null;
            List<String> raw = new ArrayList<>();
            if (ls != null) {
                raw.add("liability_shift=" + ls);
            }
            if (status != null) {
                raw.add("authentication_status=" + status);
            }
            String enrollment = text(tds, "enrollment_status");
            if (enrollment != null) {
                raw.add("enrollment_status=" + enrollment);
            }
            tdsRaw = raw.isEmpty() ? null : String.join(";", raw);
        }
        return new CardChecks(
                avs[0], avs[1], avs[2], avsCode, cvv(cvvCode), cvvCode, threeDs, shift, null, tdsRaw, null, null);
    }

    /** AVS 码 → [综合, 地址, 邮编]（Visa / MasterCard / Discover / Amex 字母码与 Maestro 数字码）；没有码时全空。 */
    static CardChecks.Check[] avs(String code) {
        CardChecks.Check m = CardChecks.Check.MATCH;
        CardChecks.Check n = CardChecks.Check.NO_MATCH;
        CardChecks.Check u = CardChecks.Check.UNAVAILABLE;
        if (code == null) {
            return new CardChecks.Check[] {null, null, null};
        }
        return switch (code) {
            case "Y", "X", "D", "F", "M", "0" -> new CardChecks.Check[] {m, m, m};
            case "A" -> new CardChecks.Check[] {CardChecks.Check.PARTIAL, m, n};
            case "B" -> new CardChecks.Check[] {CardChecks.Check.PARTIAL, m, u};
            case "Z", "W" -> new CardChecks.Check[] {CardChecks.Check.PARTIAL, n, m};
            case "P" -> new CardChecks.Check[] {CardChecks.Check.PARTIAL, u, m};
            case "2" -> new CardChecks.Check[] {CardChecks.Check.PARTIAL, null, null};
            case "N", "C", "1" -> new CardChecks.Check[] {n, n, n};
            default -> new CardChecks.Check[] {u, u, u}; // E、G、I、R、S、U、3、4：不支持或未返回
        };
    }

    /** CVV 码：M / 0 匹配，N / 1 不匹配，P / S 未处理，其余（U、X、E、2–4）不可用。 */
    static CardChecks.Check cvv(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "M", "0" -> CardChecks.Check.MATCH;
            case "N", "1" -> CardChecks.Check.NO_MATCH;
            case "P", "S" -> CardChecks.Check.UNCHECKED;
            default -> CardChecks.Check.UNAVAILABLE;
        };
    }

    /** three_d_secure.authentication_status：Y 通过、A 已尝试、N / R 失败或拒绝，其余（U、C、D、I）未完成。 */
    static CardChecks.ThreeDs threeDs(String status) {
        if (status == null) {
            return CardChecks.ThreeDs.NOT_PERFORMED;
        }
        return switch (status) {
            case "Y" -> CardChecks.ThreeDs.AUTHENTICATED;
            case "A" -> CardChecks.ThreeDs.ATTEMPTED;
            case "N", "R" -> CardChecks.ThreeDs.FAILED;
            default -> CardChecks.ThreeDs.NOT_PERFORMED;
        };
    }

    static PaymentOutcome paymentResult(JsonNode order) {
        JsonNode cap = capture(order);
        PaymentStatus st = status(order);
        return PaymentOutcome.of(
                st,
                text(order, "id"),
                FrontAction.none(),
                st == PaymentStatus.FAILED ? "CAPTURE_" + text(cap, "status") : null,
                st == PaymentStatus.FAILED ? FailReason.CARD_DECLINED : null);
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

    static RefundStatus refundStatus(String s) {
        if (s == null) {
            return RefundStatus.PENDING;
        }
        return switch (s) {
            case "COMPLETED" -> RefundStatus.SUCCEEDED;
            case "FAILED" -> RefundStatus.FAILED;
            case "CANCELLED" -> RefundStatus.CANCELED;
            default -> RefundStatus.PENDING;
        };
    }

    static RefundOutcome refundResult(JsonNode r) {
        RefundStatus st = refundStatus(text(r, "status"));
        String reason = text(r.path("status_details"), "reason");
        return RefundOutcome.of(
                st,
                text(r, "id"),
                money(r.path("amount")),
                st == RefundStatus.FAILED ? (reason == null ? "REFUND_FAILED" : reason) : null);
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

    /** 争议费流水与对账明细的余额交易号：争议号 + 后缀（PayPal 的结案通知不带 T0114 的交易号，两边都用这个约定）。 */
    static final String DISPUTE_FEE_SUFFIX = ":fee";

    /**
     * 争议的资金移动（fund_movements，只看卖家一方）→ 余额交易。PayPal 在索赔期只冻结（HOLD_PLACED / HOLD_RELEASED，交易明细 T1110 / T1111，
     * 状态 P / D），钱没有离开账户，不记账；结案时的 DISPUTE_SETTLEMENT（卖家借记 = 扣回，明细 T1106）记 DISPUTE（channel_ref = 争议号），
     * DISPUTE_FEE（明细 T0114）记争议费（余额交易号 = 争议号 + {@value #DISPUTE_FEE_SUFFIX}，正 = 平台付出）。2026-12-04 沙箱裁决核实。
     *
     * <p>没有可记账的移动时返回一条金额为 0 的占位，表示渠道已给出资金明细：支付模块对“没有资金明细”的正式争议会按事件类型兜底记一笔扣款
     * （Stripe 立案即扣款），PayPal 冻结不是扣款，不能走兜底。连币种都拿不到时返回空。
     */
    static List<DisputeFunds> disputeFunds(JsonNode d) {
        String disputeId = text(d, "dispute_id");
        List<DisputeFunds> out = new ArrayList<>();
        Currency currency = null;
        for (JsonNode m : d.path("fund_movements")) {
            Money amount = money(m.path("amount"));
            if (amount == null || !"SELLER".equals(text(m, "party"))) {
                continue;
            }
            currency = amount.currency();
            boolean debit = "DEBIT".equals(text(m, "type"));
            String reason = text(m, "reason");
            if ("DISPUTE_SETTLEMENT".equals(reason)) {
                out.add(new DisputeFunds(disputeId, debit ? amount.negate() : amount, Money.zero(currency)));
            } else if ("DISPUTE_FEE".equals(reason)) {
                out.add(new DisputeFunds(
                        disputeId + DISPUTE_FEE_SUFFIX + (debit ? "" : "-refund"),
                        Money.zero(currency),
                        debit ? amount : amount.negate()));
            }
        }
        if (out.isEmpty()) {
            Money disputed = money(d.path("dispute_amount"));
            Currency c = currency != null ? currency : disputed == null ? null : disputed.currency();
            if (c != null) {
                out.add(new DisputeFunds(disputeId + ":hold", Money.zero(c), Money.zero(c)));
            }
        }
        return out;
    }

    static DisputeDetails disputeResult(JsonNode d) {
        return new DisputeDetails(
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
    static EventType standardType(String type, JsonNode resource) {
        return switch (type) {
            case "PAYMENT.CAPTURE.COMPLETED" -> EventType.PAYMENT_SUCCEEDED;
            case "PAYMENT.CAPTURE.PENDING" -> EventType.PAYMENT_PROCESSING;
            case "PAYMENT.CAPTURE.DECLINED", "PAYMENT.CAPTURE.DENIED" -> EventType.PAYMENT_FAILED;
            case "PAYMENT.CAPTURE.REFUNDED" -> EventType.REFUND_SUCCEEDED;
            case "PAYMENT.REFUND.FAILED", "PAYMENT.REFUND.CANCELLED" -> EventType.REFUND_FAILED;
            case "PAYMENT.REFUND.PENDING" -> EventType.REFUND_UPDATED;
            case "CUSTOMER.DISPUTE.CREATED" ->
                disputeStatus(resource).startsWith("warning_") ? EventType.DISPUTE_UPDATED : EventType.DISPUTE_OPENED;
            case "CUSTOMER.DISPUTE.UPDATED" ->
                disputeStatus(resource).startsWith("warning_")
                        ? EventType.DISPUTE_UPDATED
                        : EventType.DISPUTE_FUNDS_WITHDRAWN;
            case "CUSTOMER.DISPUTE.RESOLVED" -> EventType.DISPUTE_CLOSED;
            default -> null;
        };
    }

    static ParsedWebhook event(JsonNode evt) {
        String id = text(evt, "id");
        String type = text(evt, "event_type");
        if (id == null || type == null) {
            throw SpiException.invalidRequest(
                    PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "paypal event without id or type");
        }
        JsonNode res = evt.path("resource");
        Instant at = instant(text(evt, "create_time"));
        EventType st = IGNORED_EVENTS.contains(type) || !res.isObject() ? null : standardType(type, res);
        if (st == null) {
            return new ParsedWebhook(id, type, null);
        }
        PaymentEvent view = switch (st) {
            case PAYMENT_SUCCEEDED, PAYMENT_PROCESSING, PAYMENT_FAILED -> {
                String orderId = text(res.path("supplementary_data").path("related_ids"), "order_id");
                yield new PaymentEvent(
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
                        st == EventType.PAYMENT_FAILED ? "CAPTURE_" + text(res, "status") : null,
                        st == EventType.PAYMENT_FAILED ? FailReason.CARD_DECLINED : null,
                        at);
            }
            case REFUND_SUCCEEDED, REFUND_FAILED, REFUND_UPDATED ->
                new PaymentEvent(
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
                        st == EventType.REFUND_FAILED
                                ? (text(res.path("status_details"), "reason") == null
                                        ? "REFUND_FAILED"
                                        : text(res.path("status_details"), "reason"))
                                : null,
                        null,
                        at);
            default ->
                new PaymentEvent(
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
                        disputeFunds(res));
        };
        return new ParsedWebhook(id, type, view);
    }

    // ---------- 对账（Transaction Search） ----------

    /**
     * 一笔交易明细 → 标准化明细（类型码见 PayPal Transaction Event Codes）：T00xx 收款 → CHARGE；T1105 / T1107 / T1108 退款 → REFUND；
     * T04xx 提现到银行 → PAYOUT；其余 ADJUSTMENT 进待办。争议冻结 / 释放（T1110 / T1111）状态是 P / D，不返回；争议结案的扣回（T1106）与争议费
     * （T0114）不带争议号，由对账端口按收款号查出争议后用 {@link #disputeLine} 合成一条 DISPUTE 明细，查不到时才按本方法记 ADJUSTMENT。
     * 符号：gross 流入为正；PayPal 的 fee_amount 为负表示平台付出，翻转为“正 = 平台付出”。只返回状态 S（成功）的明细，其余返回空。
     */
    static SettlementLine settlementLine(JsonNode t) {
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
        return new SettlementLine(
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

    /** 争议结案的明细：扣回（Payment reversal, initiated by PayPal）与争议费。 */
    static final Set<String> DISPUTE_SETTLEMENT_CODES = Set.of("T1106", "T0114");

    /** 成功（S）的争议结案明细的事件码，其余返回 null。 */
    static String disputeSettlementCode(JsonNode t) {
        JsonNode info = t.path("transaction_info");
        String code = text(info, "transaction_event_code");
        return "S".equals(text(info, "transaction_status")) && DISPUTE_SETTLEMENT_CODES.contains(code) ? code : null;
    }

    /** 明细关联的收款号（paypal_reference_id）。 */
    static String referenceId(JsonNode t) {
        return text(t.path("transaction_info"), "paypal_reference_id");
    }

    /**
     * 同一收款、同一天的争议结案明细（T1106 扣回 + T0114 争议费）→ 一条 DISPUTE 明细：channel_ref = 争议号，余额交易号 = 争议号 +
     * {@value #DISPUTE_FEE_SUFFIX}，gross = 扣回金额（负），fee = 争议费（正 = 平台付出）。与结案通知按 {@link #disputeFunds} 记的流水一一对应。
     * 没有扣回（只有争议费，如跨日）返回 null，由调用方按普通明细记 ADJUSTMENT。
     */
    static SettlementLine disputeLine(String disputeId, List<JsonNode> group) {
        Money gross = null;
        Money fee = null;
        Instant at = null;
        for (JsonNode t : group) {
            JsonNode info = t.path("transaction_info");
            Money amount = money(info.path("transaction_amount"));
            if (amount == null) {
                continue;
            }
            if ("T1106".equals(text(info, "transaction_event_code"))) {
                gross = gross == null ? amount : gross.plus(amount);
                at = instant(text(info, "transaction_initiation_date"));
            } else {
                fee = fee == null ? amount.negate() : fee.minus(amount);
            }
        }
        if (gross == null) {
            return null;
        }
        Money f = fee == null ? Money.zero(gross.currency()) : fee;
        return new SettlementLine(
                disputeId,
                disputeId + DISPUTE_FEE_SUFFIX,
                "DISPUTE",
                gross,
                f,
                gross.minus(f),
                at,
                fee == null ? "T1106" : "T1106+T0114",
                null);
    }

    /**
     * 争议列表（按收款号过滤）里选结案明细对应的争议：排除问询阶段（问询的退款是卖家主动退款，走 T1107）；只剩一个即是它，否则按争议金额等于扣回金额再筛，
     * 仍不唯一返回 null。
     */
    static String pickDispute(JsonNode list, Money reversed) {
        List<JsonNode> formal = new ArrayList<>();
        for (JsonNode d : list.path("items")) {
            if (!"INQUIRY".equals(text(d, "dispute_life_cycle_stage"))) {
                formal.add(d);
            }
        }
        if (formal.size() == 1) {
            return text(formal.get(0), "dispute_id");
        }
        if (reversed == null) {
            return null;
        }
        List<JsonNode> sameAmount = formal.stream()
                .filter(d -> {
                    Money m = money(d.path("dispute_amount"));
                    Money abs = reversed.isNegative() ? reversed.negate() : reversed;
                    return m != null && m.currency().equals(abs.currency()) && m.compareTo(abs) == 0;
                })
                .toList();
        return sameAmount.size() == 1 ? text(sameAmount.get(0), "dispute_id") : null;
    }

    static String lineType(String code) {
        if (code == null) {
            return "ADJUSTMENT";
        }
        if (code.startsWith("T00")) {
            return "CHARGE";
        }
        if (Set.of("T1105", "T1107", "T1108").contains(code)) {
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
