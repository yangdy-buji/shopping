package com.yuanyuan.trade.application.order;

import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.type.TypeReference;

/**
 * 给微信与支付宝看的商品描述（cn-#128、cn-#133）：微信支付下单的 description、发货信息的 item_desc 与支付宝的订单标题共用，微信「小程序购物订单」原样展示给买家。
 * 每行为“标题 规格 数量”，多行用「；」连接；超过 {@link #MAX} 字时只写首个商品并注明“等N种商品”。
 */
public final class GoodsText {

    /** 微信 description 上限 127、item_desc 上限 120，统一按 120（码点）。 */
    static final int MAX = 120;

    /** 一行：label 为标题加规格，suffix 为数量。 */
    record Line(String label, String suffix) {
        String text() {
            return label + suffix;
        }
    }

    private GoodsText() {}

    /** 整笔支付的商品描述，如“保温杯 白色 ×2；雨伞 ×1”；附属服务与赠品不写（只有它们时才写）；没有可用标题时返回 null。 */
    public static String ofOrder(List<OrderItemRow> items) {
        List<OrderItemRow> main = items.stream()
                .filter(i -> i.parentItemId == null && !ItemType.GIFT.name().equals(i.itemType))
                .toList();
        List<Line> lines = new ArrayList<>();
        for (OrderItemRow i : main.isEmpty() ? items : main) {
            add(lines, i, i.quantity, " ×");
        }
        return join(lines);
    }

    /** 加一行；没有标题的行不写，没有数量时只写标题与规格。 */
    static void add(List<Line> lines, OrderItemRow item, BigDecimal quantity, String times) {
        String label = item == null ? "" : label(item);
        if (!label.isEmpty()) {
            lines.add(new Line(
                    label,
                    quantity == null
                            ? ""
                            : times + quantity.stripTrailingZeros().toPlainString()));
        }
    }

    static String join(List<Line> lines) {
        if (lines.isEmpty()) {
            return null;
        }
        String all = String.join("；", lines.stream().map(Line::text).toList());
        if (length(all) <= MAX) {
            return all;
        }
        Line first = lines.getFirst();
        String tail = first.suffix() + (lines.size() == 1 ? "" : " 等" + lines.size() + "种商品");
        int room = Math.max(0, MAX - length(tail));
        String label = first.label();
        return (length(label) <= room ? label : label.substring(0, label.offsetByCodePoints(0, room))) + tail;
    }

    /** 标题加规格；下单时的标题可能已带规格后缀，标题里已有的规格值不重复写。 */
    private static String label(OrderItemRow item) {
        String s = clean(item.title);
        if (s.isEmpty()) {
            return s;
        }
        for (SaleAttr a : specs(item)) {
            String v = clean(a.value());
            if (!v.isEmpty() && !s.contains(v)) {
                s = s + " " + v;
            }
        }
        return s;
    }

    /** 规格读不出来只少写规格，不能挡住付款与发货信息上传。 */
    private static List<SaleAttr> specs(OrderItemRow item) {
        try {
            List<SaleAttr> attrs = TradeJson.read(item.saleAttrs, new TypeReference<List<SaleAttr>>() {});
            return attrs == null ? List.of() : attrs;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** description 会原样进微信对账单（逗号分列、反引号前缀），半角逗号换成全角，反引号与控制字符去掉。 */
    private static String clean(String v) {
        return v == null
                ? ""
                : v.replace(',', '，').replaceAll("[`\\p{Cntrl}\\s]+", " ").trim();
    }

    private static int length(String s) {
        return s.codePointCount(0, s.length());
    }
}
