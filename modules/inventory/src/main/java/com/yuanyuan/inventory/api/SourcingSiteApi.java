package com.yuanyuan.inventory.api;

import java.util.List;

/**
 * 站点初始化用的选仓规则对齐（中国站设计 §5.7 第 4 条，变更 cn-#35）：两站跑同一组迁移，自营商家的规则链种子是美国站的五条；
 * 中国站的 {@code site-init} 调本接口把按省份就近（NEAREST_PROVINCE）加进规则链。调用方：app 的站点初始化（审计在调用方记）。
 */
public interface SourcingSiteApi {

    /**
     * 中国站（country = CN）：商家已有规则链却没有 NEAREST_PROVINCE 时，插在 WHOLE_ORDER 之后（没有 WHOLE_ORDER 则排第一）并启用，
     * 其余规则的顺序、启停与参数不变；已有 NEAREST_PROVINCE（运营可能已调整）或没有规则链（按站点默认顺序，已含该规则）时不动。
     * 其他国家什么都不做。幂等。
     *
     * @return 新增的规则（空 = 已是目标状态）
     */
    List<RuleChange> alignToCountry(String country, long sellerId);

    /** 一条规则的变更。 */
    record RuleChange(long sellerId, String ruleCode, int sortOrder, boolean enabled) {}
}
