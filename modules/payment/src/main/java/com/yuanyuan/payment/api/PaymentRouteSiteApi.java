package com.yuanyuan.payment.api;

import java.util.List;

/**
 * 站点初始化用的支付路由对齐（中国站设计 §5.4 第 3 条、§5.6 第 3 条，变更 cn-#29）：两站跑同一组迁移，库里同时有 USD 与 CNY 的
 * {@code provider_route} 行；中国站的 {@code site-init} 调本接口启用币种含站点币种的行、停用其余的行。调用方：app 的站点初始化（审计在调用方记）。
 */
public interface PaymentRouteSiteApi {

    /**
     * 幂等：已在目标状态的行不改、不列。
     *
     * @param currency 站点币种（ISO 4217）
     * @return 改了的行
     */
    List<RouteChange> alignToCurrency(String currency);

    /** 一条路由规则的启停变更。 */
    record RouteChange(long id, String provider, boolean enabled) {}
}
