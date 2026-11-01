package com.yuanyuan.product.api;

import java.util.Set;

/** 配送限制：类目默认，产品可覆盖；交易按收货地址校验，履约据此过滤承运服务。 */
public record ShipRestriction(Set<String> blockedStates, boolean noPoBox, boolean noApoFpo, String hazmatClass) {}
