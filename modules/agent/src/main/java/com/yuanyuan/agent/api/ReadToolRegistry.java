package com.yuanyuan.agent.api;

import com.yuanyuan.spi.BizContext;
import java.util.List;

/**
 * 读工具目录（平台 SPI 计划 N3）：按角色给出可用工具（写在代码里，AI 自动化页「护栏 → 权限」），并是工具调用的唯一出口——
 * 解析入参、执行、序列化、统一脱敏（字段名黑名单删除 + 字符串掩码，指标 {@code shop.agent.tool_redacted{tool}}）。
 */
public interface ReadToolRegistry {

    /** 全部工具（按名称排序）。 */
    List<ToolDescriptor> all();

    /** 角色可用的工具（按名称排序）；未知角色为空。 */
    List<ToolDescriptor> forRole(String role);

    /**
     * 以角色身份调用一个工具。工具不存在 {@link AgentError#AGT_TOOL_NOT_FOUND}；角色不可用 {@link AgentError#AGT_TOOL_NOT_ALLOWED}；
     * 入参不是合法 JSON 或类型不符 {@link AgentError#AGT_TOOL_INVALID_INPUT}。被查询对象不存在时原样抛出对方模块的错误。
     *
     * @param inputJson 入参 JSON（为空按 {@code {}}）
     */
    ToolOutput run(String role, String toolName, String inputJson, BizContext biz);

    /** 工具定义（给模型）。 */
    record ToolDescriptor(String name, String description, String inputSchema, boolean tainted) {}

    /**
     * @param json 脱敏后的输出 JSON
     * @param redactions 出口脱敏删除的字段数与掩码的值个数之和（白名单正确时应为 0）
     * @param tainted 输出含外部文本
     */
    record ToolOutput(String tool, String json, int redactions, boolean tainted) {}
}
