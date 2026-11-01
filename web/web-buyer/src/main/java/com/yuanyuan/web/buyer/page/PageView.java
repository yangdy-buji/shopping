package com.yuanyuan.web.buyer.page;

import java.util.List;
import java.util.Map;

/**
 * 页面组件树（专题“结算页与购物车组件化协议”§5.2）：web-buyer 把交易返回的领域结果（CheckoutResult / CartResult）组装为组件树返回 buyer-web。
 * 交易不感知页面结构；接口层不计算金额。迭代 2 切片 0 契约，组装器（CheckoutPageAssembler、CartPageAssembler）随切片 4 实现。
 *
 * @param pageCode CHECKOUT / CART
 * @param sid 结算会话 id，购物车为空
 * @param requestSeq 原样回显请求序号，前端只采用最新序号的结果
 * @param components 组件 id → 组件；id 由稳定键派生（如 line:{lineKey}、group:{groupKey}）
 */
public record PageView(
        String pageCode,
        String sid,
        long version,
        long requestSeq,
        Map<String, Component> components,
        Hierarchy hierarchy,
        List<PageMessage> messages) {

    /**
     * @param type address / shopGroup / line / service / slotPicker / gift / shipping / coupon / promoCode / fieldInput / summary / notice /
     *     riskChallenge / submitBar；前端不认识的类型直接忽略
     * @param data 组件数据（金额与 id 以字符串输出）
     * @param hash data 与 actions 的摘要，前端据此跳过未变化的组件
     */
    public record Component(
            String id, String type, Map<String, Object> data, List<ComponentAction> actions, String hash) {}

    /**
     * @param type 与操作类型同名，如 CHANGE_QTY（来自交易 ActionPermission.actionType）
     * @param fixedParams 固定参数，如 {lineKey}
     * @param inputParams 用户输入的参数及约束
     */
    public record ComponentAction(
            String type,
            Map<String, Object> fixedParams,
            Map<String, ParamSpec> inputParams,
            boolean enabled,
            String disabledReason) {}

    /** @param valueType INT / DECIMAL / STRING / ENUM / BOOL */
    public record ParamSpec(String valueType, Object min, Object max, List<Object> options, boolean required) {}

    /** root 与父组件 id → 子组件 id 列表（有序）。 */
    public record Hierarchy(String root, Map<String, List<String>> children) {}

    /** @param level INFO / WARN / BLOCK */
    public record PageMessage(String level, String code, String text, String componentId) {}
}
