package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.SettlementLine;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** 合单支付报文与平台类型的转换：对平台来说合单是一笔支付，扣款号就用合单号，子单只在分账与退款时出现。 */
final class WechatEcommerceMapping {

    private WechatEcommerceMapping() {}

    /** 子单号「支付流水号_两位序号」→ 合单号。 */
    static String combineNo(String splitNo) {
        int i = splitNo.lastIndexOf('_');
        return i < 0 ? splitNo : splitNo.substring(0, i);
    }

    /** 合单里的子单要么一起付成，要么都没付；状态不一致时按还没付成处理，等下一次查询。 */
    static PaymentStatus status(JsonNode combine) {
        Set<PaymentStatus> all = new HashSet<>();
        for (JsonNode sub : combine.path("sub_orders")) {
            all.add(WechatPayMapping.status(sub.path("trade_state").asString("")));
        }
        if (all.size() == 1) {
            return all.iterator().next();
        }
        return all.isEmpty() ? PaymentStatus.REQUIRES_PAYMENT_METHOD : PaymentStatus.PROCESSING;
    }

    static Money total(JsonNode combine) {
        long fen = 0;
        for (JsonNode sub : combine.path("sub_orders")) {
            fen += sub.path("amount").path("total_amount").asLong();
        }
        return WechatPayMapping.yuan(fen);
    }

    static PaymentDetails details(JsonNode o, String combineNo) {
        PaymentStatus st = status(o);
        boolean paid = st == PaymentStatus.SUCCEEDED;
        boolean failed = st == PaymentStatus.FAILED;
        String openid = o.path("combine_payer_info").path("openid").asString("");
        Money total = total(o);
        return new PaymentDetails(
                combineNo,
                st,
                total,
                paid ? total : null,
                paid ? combineNo : null,
                paid ? combineNo : null,
                failed ? "PAYERROR" : null,
                failed ? FailReason.CHANNEL_ERROR : null,
                openid.isBlank()
                        ? null
                        : new MethodPreview(
                                null, MethodType.WECHAT_PAY, "wechat:" + openid, "wechat", null, null, null, "CN"),
                null,
                null);
    }

    static PaymentEvent event(String id, String type, JsonNode r, Instant created) {
        if ("TRANSACTION.SUCCESS".equals(type)) {
            String no = r.path("combine_out_trade_no").asString(null);
            if (no == null || status(r) != PaymentStatus.SUCCEEDED) {
                return null; // 以查询结果为准
            }
            Instant at = WechatPayMapping.time(
                    r.path("sub_orders").path(0).path("success_time").asString(null), created);
            return new PaymentEvent(
                    id, EventType.PAYMENT_SUCCEEDED, type, no, no, null, null, no, total(r), null, null, null, at);
        }
        PaymentEvent e = WechatPayMapping.event(id, type, r, created);
        if (e == null) {
            return null;
        }
        String no = combineNo(e.channelPaymentId());
        return new PaymentEvent(
                e.eventId(),
                e.type(),
                e.rawType(),
                no,
                no,
                WechatEcommerceRefunds.channelRefundId(r.path("sub_mchid").asString(""), e.channelRefundId()),
                null,
                e.balanceTxnId(),
                e.amount(),
                null,
                e.channelFailCode(),
                null,
                e.occurredAt());
    }

    /** 账单里每个子单一行收款，平台按合单记一笔：同一合单的收款行相加。退款行只把所属支付换成合单号。 */
    static List<SettlementLine> mergeCharges(List<SettlementLine> lines) {
        Map<String, SettlementLine> charges = new LinkedHashMap<>();
        List<SettlementLine> out = new ArrayList<>();
        for (SettlementLine l : lines) {
            String no = combineNo(l.channelPaymentId());
            boolean charge = "CHARGE".equals(l.type());
            SettlementLine x = new SettlementLine(
                    charge ? no : l.channelRef(),
                    charge ? no : l.balanceTxnId(),
                    l.type(),
                    l.gross(),
                    l.fee(),
                    l.net(),
                    l.occurredAt(),
                    l.reportingCategory(),
                    no);
            if (charge) {
                charges.merge(no, x, WechatEcommerceMapping::add);
            } else {
                out.add(x);
            }
        }
        out.addAll(0, charges.values());
        return out;
    }

    private static SettlementLine add(SettlementLine a, SettlementLine b) {
        return new SettlementLine(
                a.channelRef(),
                a.balanceTxnId(),
                a.type(),
                a.gross().plus(b.gross()),
                a.fee().plus(b.fee()),
                a.net().plus(b.net()),
                a.occurredAt(),
                a.reportingCategory(),
                a.channelPaymentId());
    }
}
