package com.yuanyuan.web.buyer.page;

import java.util.List;
import java.util.Map;

/**
 * 组件提供者（专题“结算页与购物车组件化协议”§5.2）：按 order 依次执行，新增页面块只需新增一个实现（Spring Bean）。
 * 设计继承扩展框架的 ExtensionPoint；扩展框架一期未建，这里是普通接口（变更 #23）。
 *
 * @param <R> 交易的领域结果：CheckoutApi.CheckoutResult 或 CartApi.CartResult
 */
public interface ComponentProvider<R> {

    /** CHECKOUT / CART */
    String pageCode();

    int order();

    boolean applies(R result, PageContext ctx);

    List<PageView.Component> provide(R result, PageContext ctx);

    /** 组装上下文：查看者与实验开关等。 */
    record PageContext(Long userId, String locale, Map<String, Boolean> flags) {}
}
