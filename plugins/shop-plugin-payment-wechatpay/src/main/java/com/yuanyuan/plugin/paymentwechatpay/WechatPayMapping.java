package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Currency;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** 微信支付报文与平台类型的转换：单号、金额、时间、状态、订单 / 退款 / 回调事件。 */
final class WechatPayMapping {

    static final Currency CNY = Currency.getInstance("CNY");
    /** 商户订单号 / 退款单号允许的字符（官方：数字、大小写字母、_-|*，退款单号另可 @）。 */
    static final Pattern OUT_NO = Pattern.compile("[A-Za-z0-9_\\-|*@]{1,64}");

    private WechatPayMapping() {}

    static String outNo(String v, String what) {
        if (v == null || !OUT_NO.matcher(v).matches()) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "wechatpay " + what + " malformed");
        }
        return v;
    }

    /** 元 → 分（人民币两位小数）。 */
    static long fen(Money m) {
        if (!CNY.equals(m.currency())) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay supports CNY only");
        }
        return m.amount().movePointRight(2).longValueExact();
    }

    static Money yuan(long fen) {
        return Money.of(BigDecimal.valueOf(fen, 2), CNY);
    }

    static Money amountOf(JsonNode amount, String field) {
        JsonNode v = amount.path(field);
        return v.isMissingNode() || v.isNull() ? null : yuan(v.asLong());
    }

    static Instant time(String rfc3339, Instant fallback) {
        if (rfc3339 == null || rfc3339.isBlank()) {
            return fallback;
        }
        try {
            return OffsetDateTime.parse(rfc3339).toInstant();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** trade_state → 渠道状态。REFUND（转入退款）说明已付过款，按成功；USERPAYING 为处理中；NOTPAY 等待付款；CLOSED / REVOKED 已取消；PAYERROR 失败。 */
    static PaymentStatus status(String tradeState) {
        return switch (tradeState == null ? "" : tradeState) {
            case "SUCCESS", "REFUND" -> PaymentStatus.SUCCEEDED;
            case "USERPAYING" -> PaymentStatus.PROCESSING;
            case "CLOSED", "REVOKED" -> PaymentStatus.CANCELED;
            case "PAYERROR" -> PaymentStatus.FAILED;
            default -> PaymentStatus.REQUIRES_PAYMENT_METHOD;
        };
    }

    static RefundStatus refundStatus(String s) {
        return switch (s == null ? "" : s) {
            case "SUCCESS" -> RefundStatus.SUCCEEDED;
            case "CLOSED" -> RefundStatus.CANCELED;
            case "ABNORMAL" -> RefundStatus.FAILED;
            default -> RefundStatus.PENDING;
        };
    }

    static PaymentDetails details(JsonNode o, String outTradeNo) {
        String state = o.path("trade_state").asString("");
        PaymentStatus st = status(state);
        JsonNode amount = o.path("amount");
        Money total = amountOf(amount, "total");
        Money received = st == PaymentStatus.SUCCEEDED ? total : null;
        String txnId = o.path("transaction_id").asString(null);
        String openid = o.path("payer").path("openid").asString(null);
        MethodPreview method = openid == null || openid.isBlank()
                ? null
                : new MethodPreview(null, MethodType.WECHAT_PAY, "wechat:" + openid, "wechat", null, null, null, "CN");
        String failCode = st == PaymentStatus.FAILED ? state : null;
        return new PaymentDetails(
                o.path("out_trade_no").asString(outTradeNo),
                st,
                total,
                received,
                txnId,
                txnId,
                failCode,
                st == PaymentStatus.FAILED ? FailReason.CHANNEL_ERROR : null,
                method,
                null,
                null);
    }

    static RefundOutcome refundOutcome(JsonNode r, String outRefundNo, Money fallback) {
        String status = r.path("status").asString("");
        Money amount = amountOf(r.path("amount"), "refund");
        RefundStatus st = refundStatus(status);
        return RefundOutcome.of(
                st,
                r.path("out_refund_no").asString(outRefundNo),
                amount == null ? fallback : amount,
                st == RefundStatus.FAILED || st == RefundStatus.CANCELED ? status : null);
    }

    static PaymentEvent event(String id, String type, JsonNode r, Instant created) {
        String outTradeNo = r.path("out_trade_no").asString(null);
        String txnId = r.path("transaction_id").asString(null);
        Instant at = time(r.path("success_time").asString(null), created);
        return switch (type) {
            case "TRANSACTION.SUCCESS" ->
                new PaymentEvent(
                        id,
                        EventType.PAYMENT_SUCCEEDED,
                        type,
                        outTradeNo,
                        txnId,
                        null,
                        null,
                        txnId,
                        amountOf(r.path("amount"), "total"),
                        null,
                        null,
                        null,
                        at);
            case "REFUND.SUCCESS", "REFUND.ABNORMAL", "REFUND.CLOSED" -> {
                boolean ok = type.equals("REFUND.SUCCESS");
                yield new PaymentEvent(
                        id,
                        ok ? EventType.REFUND_SUCCEEDED : EventType.REFUND_FAILED,
                        type,
                        outTradeNo,
                        txnId,
                        r.path("out_refund_no").asString(null),
                        null,
                        r.path("refund_id").asString(null),
                        amountOf(r.path("amount"), "refund"),
                        null,
                        ok ? null : r.path("refund_status").asString(type),
                        null,
                        at);
            }
            default -> null;
        };
    }
}
