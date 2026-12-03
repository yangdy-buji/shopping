package com.yuanyuan.plugin.invoicenuonuo;

import com.yuanyuan.spi.invoice.InvoiceReasons;
import com.yuanyuan.spi.invoice.InvoiceTitle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 诺诺开放平台的签名与格式换算（纯函数）。
 *
 * <p>签名：{@code Base64(HmacSHA1(appSecret, "a=services&l=v1&p=open&k={appKey}&i={senid}&n={nonce}&t={timestamp}&f={body}"))}，UTF-8。
 * 这个口径取自两份第三方 SDK（官方原文未确认），测试向量只证明与它们一致；沙箱联调前以诺诺返回的签名错误为准（cn-#38）。
 */
final class NuonuoCodec {

    /** 诺诺的时间一律按北京时间。 */
    static final ZoneId CHINA = ZoneId.of("Asia/Shanghai");

    static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    private NuonuoCodec() {}

    static String sign(String appSecret, String appKey, String senid, String nonce, long timestamp, String body) {
        String content =
                "a=services&l=v1&p=open&k=" + appKey + "&i=" + senid + "&n=" + nonce + "&t=" + timestamp + "&f=" + body;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 unavailable", e);
        }
    }

    /** 含税单价 = 金额 ÷ 数量（最多 8 位小数，去掉末尾的 0）。 */
    static String unitPrice(BigDecimal amount, BigDecimal quantity) {
        return plain(amount.divide(quantity, 8, RoundingMode.HALF_UP));
    }

    static String plain(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return (s.scale() < 0 ? s.setScale(0) : s).toPlainString();
    }

    static String money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static String dateTime(Instant at) {
        return DATE_TIME.format(at.atZone(CHINA));
    }

    /** 开票时间：毫秒时间戳或北京时间 {@code yyyy-MM-dd HH:mm:ss}；认不出返回 {@code null}。 */
    static Instant parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        try {
            if (v.matches("\\d{10,13}")) {
                long n = Long.parseLong(v);
                return v.length() == 13 ? Instant.ofEpochMilli(n) : Instant.ofEpochSecond(n);
            }
            return LocalDateTime.parse(v, DATE_TIME).atZone(CHINA).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 把服务商说明里出现的购方信息换成 ***（诺诺的错误描述可能回显税号、名称）。 */
    static String scrub(String text, InvoiceTitle buyer) {
        if (text == null) {
            return null;
        }
        String out = text;
        for (String v : new String[] {
            buyer.name(),
            buyer.taxNo(),
            buyer.mobile(),
            buyer.email(),
            buyer.phone(),
            buyer.address(),
            buyer.bankAccount()
        }) {
            if (v != null && v.length() >= 2) {
                out = out.replace(v, "***");
            }
        }
        return out.length() > 200 ? out.substring(0, 200) : out;
    }

    /** 拒开原因码：按诺诺的错误描述归类（错误码细表未公开完整，描述关键词为准，认不出为 OTHER）。 */
    static String reasonOf(String describe) {
        String d = describe == null ? "" : describe;
        if (d.contains("额度") || d.contains("授信")) {
            return InvoiceReasons.QUOTA_EXCEEDED;
        }
        if (d.contains("销方") || d.contains("销售方") || d.contains("salerTaxNum") || d.contains("未授权")) {
            return InvoiceReasons.SELLER_INVALID;
        }
        if (d.contains("购方") || d.contains("购买方") || d.contains("buyer")) {
            return InvoiceReasons.BUYER_INVALID;
        }
        if (d.contains("编码")
                || d.contains("税率")
                || d.contains("金额")
                || d.contains("单价")
                || d.contains("数量")
                || d.contains("goods")) {
            return InvoiceReasons.LINE_INVALID;
        }
        return InvoiceReasons.OTHER;
    }
}
