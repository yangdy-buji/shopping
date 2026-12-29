package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.payment.SettlementLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 交易账单（bill_type=ALL）解析（官方「交易账单详细说明」）：首行表头，之后每行一笔明细，到「总交易单数」开头的汇总表头为止；
 * 每个字段前有一个反引号；金额单位元；交易时间 {@code yyyy-MM-dd HH:mm:ss}，按北京时间解释（微信账单按北京日出）。
 *
 * <p>映射到结算明细：交易状态 SUCCESS → CHARGE（gross = 应结订单金额，channelRef 与 balanceTxnId = 微信订单号）；REFUND → REFUND
 * （gross = −退款金额，channelRef 与 balanceTxnId = 商户退款单号，与退款端口的 channelRefundId 同口径）；手续费照账单（退款行为负，表示退回）。
 * 其余状态（如 REVOKED）不产生资金变动，跳过。
 */
final class WechatPayBill {

    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String SUMMARY_HEADER = "总交易单数";

    private WechatPayBill() {}

    static List<SettlementLine> parse(String csv) {
        return parse(csv, false);
    }

    /** @param combined 平台商户号的账单（合单支付）：退款号带上二级商户号，与退款端口的 channelRefundId 同口径 */
    static List<SettlementLine> parse(String csv, boolean combined) {
        List<SettlementLine> out = new ArrayList<>();
        String[] rows = csv.replace("﻿", "").split("\r?\n");
        Map<String, Integer> col = null;
        for (String row : rows) {
            if (row.isBlank()) {
                continue;
            }
            if (col == null) {
                col = header(row, combined);
                continue;
            }
            if (row.startsWith(SUMMARY_HEADER)) {
                break;
            }
            SettlementLine l = line(col, row.split(",", -1), combined);
            if (l != null) {
                out.add(l);
            }
        }
        return out;
    }

    private static Map<String, Integer> header(String row, boolean combined) {
        Map<String, Integer> m = new HashMap<>();
        String[] h = row.split(",", -1);
        for (int i = 0; i < h.length; i++) {
            m.put(clean(h[i]), i);
        }
        for (String required : List.of("交易时间", "微信订单号", "商户订单号", "交易状态", "货币种类", "应结订单金额", "商户退款单号", "退款金额", "手续费")) {
            if (!m.containsKey(required)) {
                throw new IllegalArgumentException("bill header lacks column " + required);
            }
        }
        if (combined && !m.containsKey("特约商户号")) {
            throw new IllegalArgumentException("bill header lacks column 特约商户号");
        }
        return m;
    }

    private static SettlementLine line(Map<String, Integer> col, String[] f, boolean combined) {
        String state = get(col, f, "交易状态");
        Currency currency = Currency.getInstance(get(col, f, "货币种类").isEmpty() ? "CNY" : get(col, f, "货币种类"));
        Instant at =
                LocalDateTime.parse(get(col, f, "交易时间"), TIME).atZone(BEIJING).toInstant();
        String txnId = get(col, f, "微信订单号");
        String outTradeNo = get(col, f, "商户订单号");
        Money fee = money(get(col, f, "手续费"), currency);
        switch (state) {
            case "SUCCESS" -> {
                Money gross = money(get(col, f, "应结订单金额"), currency);
                return new SettlementLine(
                        txnId, txnId, "CHARGE", gross, fee, gross.minus(fee), at, "charge", outTradeNo);
            }
            case "REFUND" -> {
                String outRefundNo = get(col, f, "商户退款单号");
                if (combined) {
                    outRefundNo = WechatEcommerceRefunds.channelRefundId(get(col, f, "特约商户号"), outRefundNo);
                }
                Money gross = money(get(col, f, "退款金额"), currency).negate();
                return new SettlementLine(
                        outRefundNo, outRefundNo, "REFUND", gross, fee, gross.minus(fee), at, "refund", outTradeNo);
            }
            default -> {
                return null;
            }
        }
    }

    private static String get(Map<String, Integer> col, String[] f, String name) {
        int i = col.get(name);
        return i < f.length ? clean(f[i]) : "";
    }

    private static String clean(String v) {
        String s = v.trim();
        return s.startsWith("`") ? s.substring(1).trim() : s;
    }

    private static Money money(String v, Currency currency) {
        return Money.of(v.isEmpty() ? BigDecimal.ZERO : new BigDecimal(v), currency);
    }
}
