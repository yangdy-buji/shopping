package com.yuanyuan.search.domain;

import com.yuanyuan.common.Money;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Google Merchant Center 商品数据文件（RSS 2.0 + {@code g:} 命名空间，纯函数）。字段口径见 Google 商品数据规范
 * （Product data specification）：必填 id、title、description、link、image_link、availability、price、condition，
 * 以及 brand + gtin（或 mpn），三者都没有时 identifier_exists = no。
 */
public final class MerchantFeedXml {

    public static final String NS_G = "http://base.google.com/ns/1.0";
    static final int MAX_TITLE = 150;
    static final int MAX_DESCRIPTION = 5000;
    private static final String HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";

    private MerchantFeedXml() {}

    public enum Availability {
        IN_STOCK("in_stock"),
        OUT_OF_STOCK("out_of_stock");

        public final String code;

        Availability(String code) {
            this.code = code;
        }
    }

    /**
     * 一条商品。
     *
     * @param price 原价（g:price）
     * @param salePrice 促销价，低于原价时输出 g:sale_price，否则为空
     * @param gtin 合法 GTIN（见 {@link Gtins}），没有为空
     * @param mpn 型号，没有为空
     * @param identifierExists false 时输出 identifier_exists = no，且不输出 gtin、mpn
     * @param condition new / refurbished / used
     * @param productType 后台类目路径（"A &gt; B &gt; C"），没有为空
     */
    public record Item(
            String id,
            String title,
            String description,
            String link,
            String imageLink,
            Availability availability,
            Money price,
            Money salePrice,
            String brand,
            String gtin,
            String mpn,
            boolean identifierExists,
            String condition,
            String productType) {}

    public static byte[] render(String channelTitle, String channelLink, List<Item> items) {
        StringBuilder sb = new StringBuilder(HEADER)
                .append("<rss version=\"2.0\" xmlns:g=\"")
                .append(NS_G)
                .append("\">\n<channel>\n");
        tag(sb, "  ", "title", channelTitle);
        tag(sb, "  ", "link", channelLink);
        tag(sb, "  ", "description", channelTitle + " product feed");
        for (Item it : items) {
            sb.append("  <item>\n");
            tag(sb, "    ", "g:id", it.id());
            tag(sb, "    ", "title", truncate(it.title(), MAX_TITLE));
            tag(sb, "    ", "description", truncate(it.description(), MAX_DESCRIPTION));
            tag(sb, "    ", "link", it.link());
            tag(sb, "    ", "g:image_link", it.imageLink());
            tag(sb, "    ", "g:availability", it.availability().code);
            tag(sb, "    ", "g:price", price(it.price()));
            if (it.salePrice() != null) {
                tag(sb, "    ", "g:sale_price", price(it.salePrice()));
            }
            tag(sb, "    ", "g:brand", it.brand());
            if (it.identifierExists()) {
                if (it.gtin() != null) {
                    tag(sb, "    ", "g:gtin", it.gtin());
                }
                if (it.mpn() != null) {
                    tag(sb, "    ", "g:mpn", it.mpn());
                }
            } else {
                tag(sb, "    ", "g:identifier_exists", "no");
            }
            tag(sb, "    ", "g:condition", it.condition());
            if (it.productType() != null) {
                tag(sb, "    ", "g:product_type", it.productType());
            }
            sb.append("  </item>\n");
        }
        return sb.append("</channel>\n</rss>\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 两位小数 + 空格 + ISO 4217 币种，如 {@code 12.34 USD}。 */
    public static String price(Money m) {
        return m.amount().setScale(2, RoundingMode.HALF_UP).toPlainString() + " "
                + m.currency().getCurrencyCode();
    }

    static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        // 不在代理对中间截断
        int end = Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max;
        return s.substring(0, end);
    }

    private static void tag(StringBuilder sb, String indent, String name, String value) {
        sb.append(indent).append('<').append(name).append('>');
        sb.append(escape(value == null ? "" : value));
        sb.append("</").append(name).append(">\n");
    }

    static String escape(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> {
                    // XML 1.0 不允许的控制字符直接丢弃（商品文案来自外部货源）
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
