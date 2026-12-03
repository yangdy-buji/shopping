package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.payment.SettlementLine;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 交易账单（bill_type=trade）解析（官方「对账单说明」）：下载的是 zip，内含 GBK 编码的「业务明细」与「业务明细(汇总)」两个 CSV，只读前者。
 * 以 {@code #} 开头的是说明与合计行；表头含「支付宝交易号」；字段可能带空格或制表符；金额单位元；时间 {@code yyyy-MM-dd HH:mm:ss}，按北京时间解释。
 *
 * <p>映射到结算明细：业务类型「交易」→ CHARGE（gross = 商家实收，channelRef 与 balanceTxnId = 支付宝交易号）；「退款」→ REFUND（gross = −|商家实收|，
 * channelRef 与 balanceTxnId = {@code 商户订单号:退款请求号}，与退款端口的 channelRefundId 同口径）。服务费在账单里扣费为负、退回为正，
 * 结算明细的 fee 以平台付出为正，所以取相反数。其余业务类型跳过。
 */
final class AlipayBill {

    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    static final Charset GBK = Charset.forName("GBK");
    private static final Currency CNY = Currency.getInstance("CNY");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private AlipayBill() {}

    /** 从账单 zip 里取「业务明细」CSV（不是汇总）并解析；找不到抛 IllegalArgumentException。 */
    static List<SettlementLine> parseZip(byte[] zip) {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), GBK)) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                String name = e.getName();
                if (!e.isDirectory() && name.contains("业务明细") && !name.contains("汇总")) {
                    return parse(new String(in.readAllBytes(), GBK));
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("bill zip unreadable");
        }
        throw new IllegalArgumentException("bill zip has no detail csv");
    }

    static List<SettlementLine> parse(String csv) {
        List<SettlementLine> out = new ArrayList<>();
        Map<String, Integer> col = null;
        for (String row : csv.replace("﻿", "").split("\r?\n")) {
            String t = row.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            if (col == null) {
                if (t.contains("支付宝交易号")) {
                    col = header(t);
                }
                continue;
            }
            SettlementLine l = line(col, t.split(",", -1));
            if (l != null) {
                out.add(l);
            }
        }
        if (col == null) {
            throw new IllegalArgumentException("bill has no header");
        }
        return out;
    }

    private static Map<String, Integer> header(String row) {
        Map<String, Integer> m = new HashMap<>();
        String[] h = row.split(",", -1);
        for (int i = 0; i < h.length; i++) {
            m.put(name(h[i]), i);
        }
        for (String required : List.of("支付宝交易号", "商户订单号", "业务类型", "完成时间", "商家实收", "服务费", "退款批次号/请求号")) {
            if (!m.containsKey(required)) {
                throw new IllegalArgumentException("bill header lacks column " + required);
            }
        }
        return m;
    }

    /** 表头去掉单位后缀「（元）」/「(元)」与空白。 */
    private static String name(String h) {
        return h.trim().replace("（元）", "").replace("(元)", "").trim();
    }

    private static SettlementLine line(Map<String, Integer> col, String[] f) {
        String type = get(col, f, "业务类型");
        String tradeNo = get(col, f, "支付宝交易号");
        String outTradeNo = get(col, f, "商户订单号");
        String finished = get(col, f, "完成时间");
        if (finished.isEmpty()) {
            return null;
        }
        Instant at = LocalDateTime.parse(finished, TIME).atZone(BEIJING).toInstant();
        BigDecimal received = decimal(get(col, f, "商家实收"));
        Money fee = Money.of(decimal(get(col, f, "服务费")).negate(), CNY);
        switch (type) {
            case "交易" -> {
                Money gross = Money.of(received.abs(), CNY);
                return new SettlementLine(
                        tradeNo, tradeNo, "CHARGE", gross, fee, gross.minus(fee), at, "charge", outTradeNo);
            }
            case "退款" -> {
                String ref = AlipayPaymentProvider.refundId(outTradeNo, get(col, f, "退款批次号/请求号"));
                Money gross = Money.of(received.abs().negate(), CNY);
                return new SettlementLine(ref, ref, "REFUND", gross, fee, gross.minus(fee), at, "refund", outTradeNo);
            }
            default -> {
                return null;
            }
        }
    }

    private static String get(Map<String, Integer> col, String[] f, String name) {
        int i = col.get(name);
        return i < f.length ? f[i].trim() : "";
    }

    private static BigDecimal decimal(String v) {
        return v.isEmpty() ? BigDecimal.ZERO : new BigDecimal(v).setScale(2, java.math.RoundingMode.UNNECESSARY);
    }
}
