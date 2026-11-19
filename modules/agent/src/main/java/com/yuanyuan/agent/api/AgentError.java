package com.yuanyuan.agent.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** AI 智能体错误码（前缀 AGT_；平台 SPI 计划 N1）。调用方据这些错误码降级（AI 自动化页「护栏 → 降级」：AI 类动作停止，规则类照常）。 */
public enum AgentError implements ErrorCode {
    /** 开关 agent.ai 关闭：不发请求。 */
    AGT_AI_DISABLED(ErrorCategory.UNAVAILABLE, "AI features are turned off."),
    /** 本月 AI 额度已用完（总预算或角色子预算）。 */
    AGT_AI_BUDGET_EXHAUSTED(ErrorCategory.UNAVAILABLE, "The AI budget for this month has been used up."),
    /** 提示变量里有个人信息（姓名、邮箱、电话、街道地址、卡号）：拒绝调用。 */
    AGT_PII_IN_PROMPT(ErrorCategory.INVALID_ARGUMENT, "Personal information can't be sent to the AI model."),
    /** 提示词版本未登记、文件缺失或正文与登记的哈希不一致。 */
    AGT_PROMPT_NOT_FOUND(ErrorCategory.INTERNAL, "The prompt version is not registered."),
    /** 提示词引用的变量没有给出。 */
    AGT_PROMPT_VARIABLE_MISSING(ErrorCategory.INVALID_ARGUMENT, "A prompt variable is missing."),
    /** AI 服务不可用（提供方错误、包未加载、熔断打开等）。 */
    AGT_AI_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "The AI service is unavailable. Please try again later."),
    /** 批次不存在。 */
    AGT_AI_BATCH_NOT_FOUND(ErrorCategory.NOT_FOUND, "The AI batch was not found."),
    /** 批次还没有结束。 */
    AGT_AI_BATCH_NOT_ENDED(ErrorCategory.CONFLICT, "The AI batch has not finished yet."),
    /** 素材不存在（G1）。 */
    AGT_ASSET_NOT_FOUND(ErrorCategory.NOT_FOUND, "The asset was not found."),
    /** 素材登记或改授权的参数不合法（类型、来源、地址、授权范围）。 */
    AGT_ASSET_INVALID(ErrorCategory.INVALID_ARGUMENT, "The asset details are not valid."),
    /** 素材已被他人修改（条件更新冲突），请刷新后重试。 */
    AGT_ASSET_VERSION_CONFLICT(ErrorCategory.CONFLICT, "The asset was changed by someone else. Refresh and try again."),
    /** 内容检查的文本为空或过长。 */
    AGT_CONTENT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The text to check is empty or too long.");

    private final ErrorCategory category;
    private final String message;

    AgentError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return message;
    }
}
