package com.yuanyuan.trade.api;

import java.time.Instant;
import java.util.List;

/** 遍历当前阶段的动作，逐个调用 {@link OrderActionPolicy#evaluate}，供订单卡片与详情展示。 */
public interface OrderActionCalculator {

    List<ActionView> compute(OrderActionPolicy.OrderActionContext ctx, Viewer viewer, Instant now);
}
