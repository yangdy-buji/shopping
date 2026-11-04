package com.yuanyuan.trade.api;

import java.util.List;
import java.util.Map;

/**
 * 交易流程查看（只读；管理后台 #23，专题“交易流程定制”，变更 iteration-5 #252）。一期没有 XML 流程定义：内容来自内置流程
 * {@code BuiltinFlow}（展示与执行同一来源），超时的当前值来自 sys_config，在途数量按子单锁定的 flow_code / 版本统计。
 */
public interface FlowQueryApi {

    List<FlowView> listFlows();

    /**
     * @param orderFlowType 订单流程类型（一期 5 种）
     * @param flowCode 下单时锁定的流程定义
     * @param inFlightOrders 该类型未到终态的子单数
     */
    record FlowView(
            String orderFlowType,
            String flowCode,
            int flowVersion,
            String name,
            boolean hasLogistics,
            long inFlightOrders,
            List<StageView> stages) {}

    /**
     * @param actions 查看方 → 动作白名单（是否可点另由 OrderActionPolicy 按订单事实判定）
     * @param nextStages 可迁移到的阶段
     */
    record StageView(
            String code,
            String mainStatus,
            String buyerLabel,
            String opsLabel,
            Map<String, List<String>> actions,
            List<String> nextStages,
            List<TimeoutView> timeouts,
            long orders) {}

    /**
     * @param action 超时后发生什么
     * @param configKey sys_config 键（可在“参数与功能开关”调整）
     * @param currentValue 当前值
     */
    record TimeoutView(String action, String configKey, String currentValue) {}
}
