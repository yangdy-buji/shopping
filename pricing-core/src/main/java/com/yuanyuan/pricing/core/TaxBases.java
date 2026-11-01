package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 交易 TAX 步骤（60）组装税务请求用的计税基数（此时 ITEM_PRICE、优惠、运费与运费优惠已落账）：
 * 行的原价与优惠（TaxProvider.TaxLine 的 amount / discount 由交易按约定映射），子单运费扣除运费优惠后的金额；
 * 以及计价输入摘要（SUBMIT 与 CONFIRM 快照的摘要一致时复用快照的税务计算 ID，交易“计价流水线”TaxStep）。
 */
public final class TaxBases {

    private TaxBases() {}

    /**
     * @param gross ITEM_PRICE 之和
     * @param discount 行级优惠之和（正数：满减 + 券 + 赠品冲减 + 单品直降）
     */
    public record LineBase(String lineKey, Money gross, Money discount) {
        /** 优惠后的应税基数，不小于 0。 */
        public Money net() {
            Money n = gross.minus(discount);
            return n.isNegative() ? Money.zero(n.currency()) : n;
        }
    }

    public static LineBase line(PriceContext ctx, String lineKey) {
        Money gross = Money.zero(ctx.currency());
        Money discount = Money.zero(ctx.currency());
        for (AmountDetail d : ctx.details()) {
            if (!lineKey.equals(d.lineKey())) {
                continue;
            }
            if (d.component() == AmountComponent.ITEM_PRICE) {
                gross = gross.plus(d.amount());
            } else if (PriceResultAssembler.LINE_DISCOUNTS.contains(d.component())) {
                discount = discount.minus(d.amount());
            }
        }
        return new LineBase(lineKey, gross, discount);
    }

    /** 子单运费 = FREIGHT + SHIPPING_PROMO，不小于 0。 */
    public static Money freight(PriceContext ctx, String groupKey) {
        Money sum = Money.zero(ctx.currency());
        for (AmountDetail d : ctx.details()) {
            if (d.lineKey() == null
                    && groupKey.equals(d.groupKey())
                    && (d.component() == AmountComponent.FREIGHT || d.component() == AmountComponent.SHIPPING_PROMO)) {
                sum = sum.plus(d.amount());
            }
        }
        return sum.isNegative() ? Money.zero(ctx.currency()) : sum;
    }

    /**
     * 计税输入摘要（SHA-256 十六进制）：币种、收货地址、各分组发货地与运费、各行税码 / 数量 / 原价 / 优惠。只含哈希，可存入计价快照。
     */
    public static String inputDigest(PriceContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append(ctx.currency().getCurrencyCode()).append('|');
        ShipToAddress a = ctx.shipTo();
        if (a != null) {
            sb.append(a.line1())
                    .append('|')
                    .append(a.line2())
                    .append('|')
                    .append(a.city())
                    .append('|')
                    .append(a.state())
                    .append('|')
                    .append(a.zip())
                    .append('|')
                    .append(a.country());
        }
        for (SplitGroup g : ctx.groups()) {
            sb.append("\nG|")
                    .append(g.groupKey())
                    .append('|')
                    .append(g.shipFromState())
                    .append('|')
                    .append(g.shipFromZip())
                    .append('|')
                    .append(freight(ctx, g.groupKey()).toPlainString());
            for (String key : g.lineKeys()) {
                PriceLine l = ctx.line(key).orElse(null);
                LineBase base = line(ctx, key);
                sb.append("\nL|")
                        .append(key)
                        .append('|')
                        .append(l == null ? null : l.taxCode())
                        .append('|')
                        .append(l == null ? null : l.quantity())
                        .append('|')
                        .append(base.gross().toPlainString())
                        .append('|')
                        .append(base.discount().toPlainString());
            }
        }
        return sha256(sb.toString());
    }

    static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
