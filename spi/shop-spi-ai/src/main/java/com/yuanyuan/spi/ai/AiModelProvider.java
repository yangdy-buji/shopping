package com.yuanyuan.spi.ai;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * AI 模型提供方（当前 Claude API；AI 自动化页「智能体架构 → 组成」：AI 模型作为一项商业能力经 SPI 接入，换模型或加模型不改平台代码）。
 *
 * <p>单次补全是必备操作；支持异步批量接口（半价、24 小时内完成）的提供方另给 {@link #batches()}。声明的 {@link AiCapability} 必须与端口一致
 * （TCK {@code AiModelProviderTck} 校验）。
 *
 * <p>约定：
 *
 * <ul>
 *   <li>方法以 {@code CallContext} 为首参：API key 从 {@code ctx.credentials()} 取（凭证名 {@code apiKey}），base-url、档位缺省模型等从
 *       {@code ctx.settings()} 取；包不读进程环境变量。
 *   <li>模型拒答（{@code stopReason = refusal}）不抛异常，作为结果返回，由平台处理。
 *   <li>错误分类：429 → {@code RATE_LIMITED}（带 retry-after）；5xx、529 与连接失败 → {@code RETRYABLE}；401 / 403 → {@code AUTH_FAILED}；
 *       400 等请求错误 → {@code INVALID_REQUEST}；余额不足（402）→ {@code QUOTA_EXHAUSTED}；读超时 → {@code UNKNOWN_OUTCOME}。
 *   <li>花费不由包计：包只回报用量（{@link Usage}），单价、月预算与审计在平台侧（评审页模块命名表：预算、审计留平台）。
 *   <li>请求与结果里的提示词、输出可能含业务数据，包的日志与异常消息不得输出它们。
 *   <li>1.1（平台 SPI 计划 X1-1）：请求可带服务端工具（{@link ServerTool}，网页搜索 / 抓取），结果带引用与服务端工具次数；只有声明了
 *       {@link AiCapability#SERVER_TOOLS} 的提供方会收到带工具的请求。按次费用由平台按 {@link ServerToolUsage} 计。
 * </ul>
 */
@SpiContract(capability = "ai", version = "1.1")
public interface AiModelProvider extends CapabilityProvider {

    /** 单次补全（同步）。 */
    @SpiOperation(breaker = true, timeoutMs = AiTimeouts.COMPLETE_MS)
    CompletionResult complete(CallContext ctx, CompletionRequest request);

    /** 批量接口；不支持的提供方返回空。 */
    default Optional<BatchPort> batches() {
        return Optional.empty();
    }
}
