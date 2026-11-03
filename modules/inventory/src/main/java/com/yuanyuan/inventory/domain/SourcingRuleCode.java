package com.yuanyuan.inventory.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.inventory.api.InventoryError;
import java.util.List;

/**
 * 可排序的选仓比较规则（库存与仓储“选仓规则”第 2–4 步；sourcing_rule_config.rule_code）。默认顺序即枚举顺序。
 *
 * <p>商家未配置规则链时按 {@link #DEFAULT_ORDER} 全部启用；运营可调整顺序或停用某条（与 Shopify 订单路由的拖拽排序同一思路）。
 * 资格过滤（第 1 步）与最终平手规则（平台仓优先 → 仓库编号）不在此枚举中，始终生效，见 {@link RuleChainSourcing}。
 */
public enum SourcingRuleCode {
    /** 整单优先：能发全部剩余商品的仓优先；没有时保留覆盖金额最多的仓（拆仓选主仓）。 */
    WHOLE_ORDER,
    /** 就近：运费分区最小（参数 zoneTolerance：与最小分区相差不超过该值的都保留，默认 0）。 */
    NEAREST_ZONE,
    /** 今天还赶得上截单的仓优先。 */
    CUTOFF,
    /** 库存覆盖天数（可分配量 ÷ 近 30 天日均销量）更长的优先。 */
    COVERAGE_DAYS,
    /** 仓库优先级（越小越优先）。 */
    WAREHOUSE_PRIORITY;

    public static final List<SourcingRuleCode> DEFAULT_ORDER = List.of(values());

    public static SourcingRuleCode parse(String code) {
        try {
            return valueOf(code);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(
                    InventoryError.INV_RULE_CHAIN_INVALID,
                    MessageText.variant(InventoryError.INV_RULE_CHAIN_INVALID, "unknownRule", String.valueOf(code)));
        }
    }
}
