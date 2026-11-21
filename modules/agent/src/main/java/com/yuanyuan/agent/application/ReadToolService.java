package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.ReadTool;
import com.yuanyuan.agent.api.ReadToolRegistry;
import com.yuanyuan.agent.domain.ToolOutputRedactor;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 读工具目录与唯一出口（平台 SPI 计划 N3 步骤 1、3）：收集全部 {@link ReadTool} bean（名称重复启动失败），按角色给工具（写在代码里，
 * AI 自动化页「护栏 → 权限」），调用时解析入参 → 执行 → 序列化 → {@link ToolOutputRedactor} 统一脱敏。脱敏删除或掩码了内容时计
 * {@code shop.agent.tool_redacted{tool}}（白名单写对时应为 0，指标升高说明某个工具的输出带出了个人信息）。日志不打印入参与输出。
 */
@Service
class ReadToolService implements ReadToolRegistry {

    private static final Logger log = LoggerFactory.getLogger(ReadToolService.class);

    /**
     * 角色 → 可用的读工具（AI 自动化页「角色」）：财务助理看报表与订单；客服看订单、工单、商品；订单管家看订单、库存、工单；
     * 选品员、定价员看商品、库存、报表；商品编辑看商品与库存；营销员看商品与报表；值班运维暂不给业务数据。
     */
    static final Map<String, Set<String>> ROLE_TOOLS = Map.of(
            "finance", Set.of("reports.dashboard", "orders.get", "orders.search"),
            "cs", Set.of("orders.get", "orders.search", "cases.get", "cases.search", "products.get"),
            "order-steward", Set.of("orders.get", "orders.search", "inventory.get", "cases.get", "cases.search"),
            "selector", Set.of("products.get", "inventory.get", "reports.dashboard"),
            "pricing", Set.of("products.get", "inventory.get", "reports.dashboard"),
            "editor", Set.of("products.get", "inventory.get"),
            "marketer", Set.of("products.get", "reports.dashboard"),
            "ops", Set.of());

    private final Map<String, ReadTool<?, ?>> tools = new TreeMap<>();
    private final MeterRegistry meters;
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    ReadToolService(List<ReadTool<?, ?>> beans, MeterRegistry meters) {
        for (ReadTool<?, ?> t : beans) {
            if (tools.putIfAbsent(t.name(), t) != null) {
                throw new IllegalStateException("duplicate AI read tool: " + t.name());
            }
        }
        for (Set<String> names : ROLE_TOOLS.values()) {
            for (String n : names) {
                if (!tools.containsKey(n)) {
                    throw new IllegalStateException("role references unknown AI read tool: " + n);
                }
            }
        }
        this.meters = meters;
    }

    @Override
    public List<ToolDescriptor> all() {
        return tools.values().stream().map(ReadToolService::descriptor).toList();
    }

    @Override
    public List<ToolDescriptor> forRole(String role) {
        Set<String> names = role == null ? Set.of() : ROLE_TOOLS.getOrDefault(role, Set.of());
        return tools.values().stream()
                .filter(t -> names.contains(t.name()))
                .sorted(Comparator.comparing(ReadTool::name))
                .map(ReadToolService::descriptor)
                .toList();
    }

    @Override
    public ToolOutput run(String role, String toolName, String inputJson, BizContext biz) {
        ReadTool<?, ?> tool = toolName == null ? null : tools.get(toolName);
        if (tool == null) {
            throw new BizException(AgentError.AGT_TOOL_NOT_FOUND);
        }
        if (role == null || !ROLE_TOOLS.getOrDefault(role, Set.of()).contains(toolName)) {
            throw new BizException(AgentError.AGT_TOOL_NOT_ALLOWED);
        }
        return invoke(tool, inputJson, biz);
    }

    private <Q, R> ToolOutput invoke(ReadTool<Q, R> tool, String inputJson, BizContext biz) {
        Q query;
        try {
            query = json.readValue(inputJson == null || inputJson.isBlank() ? "{}" : inputJson, tool.queryType());
        } catch (JacksonException e) {
            throw new BizException(AgentError.AGT_TOOL_INVALID_INPUT);
        }
        R out = tool.run(query, biz);
        JsonNode tree = json.valueToTree(out);
        ToolOutputRedactor.Result r = ToolOutputRedactor.redact(tree);
        if (r.total() > 0) {
            meters.counter("shop.agent.tool_redacted", "tool", tool.name()).increment(r.total());
            log.warn(
                    "AI read tool output redacted at the exit: tool={}, removed={}, masked={}",
                    tool.name(),
                    r.removed(),
                    r.masked());
        }
        return new ToolOutput(tool.name(), json.writeValueAsString(tree), r.total(), tool.tainted());
    }

    private static ToolDescriptor descriptor(ReadTool<?, ?> t) {
        return new ToolDescriptor(t.name(), t.description(), t.inputSchema(), t.tainted());
    }
}
