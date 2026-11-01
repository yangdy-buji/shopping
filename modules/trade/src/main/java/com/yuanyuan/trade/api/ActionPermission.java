package com.yuanyuan.trade.api;

import java.util.Map;

/**
 * 购物车与结算页上各对象当前可执行的操作（专题“结算页与购物车组件化协议”§5.1）：可执行判断属于领域规则，在交易里算，
 * web-buyer 只负责挂到对应组件上（ComponentAction）。
 *
 * @param actionType 与操作类型同名，如 CHANGE_QTY、SET_SHIPPING
 * @param targetKey lineKey / groupKey / couponId 等
 * @param reason 不可用原因
 * @param constraints 如 maxQuantity、可选配送方式（值为字符串、数字、布尔或其列表，可直接序列化）
 */
public record ActionPermission(
        String actionType, String targetKey, boolean enabled, String reason, Map<String, Object> constraints) {}
