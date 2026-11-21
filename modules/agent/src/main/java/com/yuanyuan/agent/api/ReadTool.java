package com.yuanyuan.agent.api;

import com.yuanyuan.spi.BizContext;

/**
 * AI 可用的只读工具（平台 SPI 计划 N3 步骤 1；AI 自动化页「智能体架构 → 组成 → 读工具」）：包装各模块 api 包的查询接口，只读。
 *
 * <p>输出 record 只放白名单字段（内部编号、状态、金额、州、邮编前 3 位、时间），不放姓名、联系方式、街道地址、卡信息；
 * 返回前 {@link ReadToolRegistry#run} 再统一过一遍脱敏（agent 内部 {@code ToolOutputRedactor}）。工具实现是 agent 内的 Spring bean，
 * 按接口收集；名称全局唯一（重复启动失败）。
 *
 * @param <Q> 入参（可 JSON 往返的 record）
 * @param <R> 输出（可 JSON 序列化的 record）
 */
public interface ReadTool<Q, R> {

    /** 工具名，形如 {@code orders.get}。 */
    String name();

    /** 给模型看的一句话说明。 */
    String description();

    /** 入参的 JSON Schema（给模型的工具定义）。 */
    String inputSchema();

    Class<Q> queryType();

    R run(Q query, BizContext biz);

    /** 输出含外部文本（买家留言等）：读到它的任务按提示注入护栏处理（写动作 taintedInput = true，最高 L1）。 */
    default boolean tainted() {
        return false;
    }
}
