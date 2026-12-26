package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.spi.SpiException;
import java.util.regex.Pattern;

/** 平台保存的顺丰运单引用 {@code 客户订单号:运单号}；面单地址是它加前缀 {@code sf:}（不存顺丰的文件链接，链接里有顾客编码且会过期）。 */
record LabelRef(String orderId, String waybillNo) {

    static final String URL_PREFIX = "sf:";
    private static final Pattern PART = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    static LabelRef parse(String ref) {
        String s = ref == null ? "" : ref.startsWith(URL_PREFIX) ? ref.substring(URL_PREFIX.length()) : ref;
        String[] p = s.split(":", -1);
        if (p.length != 2 || !valid(p[0]) || !valid(p[1])) {
            throw SpiException.invalidRequest("not an sf shipment reference");
        }
        return new LabelRef(p[0], p[1]);
    }

    /** 能当运单号存：平台引用列宽 64 位，订单号最长 43 位。 */
    static boolean validWaybill(String no) {
        return valid(no) && no.length() <= 20;
    }

    static boolean valid(String part) {
        return part != null && PART.matcher(part).matches();
    }

    String encode() {
        return orderId + ":" + waybillNo;
    }
}
