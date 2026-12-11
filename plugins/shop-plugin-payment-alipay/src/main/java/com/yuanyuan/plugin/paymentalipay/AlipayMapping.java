package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 支付宝报文与平台类型的转换：单号、金额、时间、状态、订单 / 退款 / 回调事件。 */
final class AlipayMapping {

    static final Currency CNY = Currency.getInstance("CNY");
    /** 商户订单号 / 退款请求号：支付宝要求字母、数字、下划线（平台单号另含连字符），64 位以内。 */
    static final Pattern OUT_NO = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private AlipayMapping() {}

    static String outNo(String v, String what) {
        if (v == null || !OUT_NO.matcher(v).matches()) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "alipay " + what + " malformed");
        }
        return v;
    }

    /** 渠道退款号：商户订单号与退款请求号（查退款两个都要）。 */
    static String refundId(String outTradeNo, String outRequestNo) {
        return outTradeNo + ":" + outRequestNo;
    }

    static String yuanText(Money m) {
        if (!CNY.equals(m.currency())) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay supports CNY only");
        }
        return m.amount().setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }

    static Money yuan(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return Money.of(new BigDecimal(text.trim()), CNY);
    }

    static Instant beijing(String text, Instant fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDateTime.parse(text.trim(), TIME)
                    .atZone(AlipayBill.BEIJING)
                    .toInstant();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** trade_status → 渠道状态。没有「付款失败」：付不了款的买家留在收银台，交易到期关闭。 */
    static PaymentStatus status(String tradeStatus) {
        return switch (tradeStatus == null ? "" : tradeStatus) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> PaymentStatus.SUCCEEDED;
            case "TRADE_CLOSED" -> PaymentStatus.CANCELED;
            default -> PaymentStatus.REQUIRES_PAYMENT_METHOD;
        };
    }

    static ObjectNode outTrade(String outTradeNo) {
        ObjectNode b = AlipayPaymentProvider.JSON.createObjectNode();
        b.put("out_trade_no", outNo(outTradeNo, "out_trade_no"));
        return b;
    }

    static PaymentDetails details(JsonNode o, String outTradeNo) {
        PaymentStatus st = status(o.path("trade_status").asString(""));
        Money total = yuan(o.path("total_amount").asString(null));
        Money received = st == PaymentStatus.SUCCEEDED ? total : null;
        String tradeNo = o.path("trade_no").asString(null);
        String buyer = o.path("buyer_open_id").asString(o.path("buyer_user_id").asString(null));
        MethodPreview method = buyer == null || buyer.isBlank()
                ? null
                : new MethodPreview(null, MethodType.ALIPAY, "alipay:" + buyer, "alipay", null, null, null, "CN");
        return new PaymentDetails(
                o.path("out_trade_no").asString(outTradeNo),
                st,
                total,
                received,
                tradeNo,
                tradeNo,
                null,
                null,
                method,
                null,
                null);
    }

    /** 只发布付款成功；交易关闭（超时未付、全额退款后）不发布，由查单与关单推进；退款通知由退款应答与查询覆盖。 */
    static PaymentEvent event(String id, Map<String, String> p, Instant now) {
        String status = p.getOrDefault("trade_status", "");
        if (!status.equals("TRADE_SUCCESS") && !status.equals("TRADE_FINISHED")) {
            return null;
        }
        String tradeNo = p.get("trade_no");
        return new PaymentEvent(
                id,
                EventType.PAYMENT_SUCCEEDED,
                status,
                p.get("out_trade_no"),
                tradeNo,
                null,
                null,
                tradeNo,
                yuan(p.get("total_amount")),
                null,
                null,
                null,
                beijing(p.get("gmt_payment"), now));
    }
}
