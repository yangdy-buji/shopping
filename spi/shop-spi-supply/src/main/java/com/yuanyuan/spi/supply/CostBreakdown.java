package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.util.List;

/**
 * 供应商订单的实际成本（同一币种）。
 *
 * @param goods 货款
 * @param shipping 运费
 * @param tax 税
 * @param other 其他费用（手续费、包装费）
 * @param lines 每行实际单价（可空表，人工供应商只录总额时为空）
 */
public record CostBreakdown(Money goods, Money shipping, Money tax, Money other, List<LineCost> lines) {

    public CostBreakdown {
        Models.required(goods, "cost.goods");
        shipping = shipping == null ? Money.zero(goods.currency()) : shipping;
        tax = tax == null ? Money.zero(goods.currency()) : tax;
        other = other == null ? Money.zero(goods.currency()) : other;
        if (!shipping.currency().equals(goods.currency())
                || !tax.currency().equals(goods.currency())
                || !other.currency().equals(goods.currency())) {
            throw Models.invalid("cost components must share one currency");
        }
        lines = Models.list(lines);
    }

    /** 只有总额（人工供应商录入实付）。 */
    public static CostBreakdown totalOnly(Money total) {
        return new CostBreakdown(total, null, null, null, List.of());
    }

    public Money total() {
        return goods.plus(shipping).plus(tax).plus(other);
    }
}
