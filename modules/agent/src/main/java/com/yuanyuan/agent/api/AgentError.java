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
    /** 个人信息模式 CONVERSATION 或公开变量只对对话技能名单开放（b2b-#21）；调用方是编码错误，不是用户可处理的。 */
    AGT_PII_MODE_NOT_ALLOWED(
            ErrorCategory.INVALID_ARGUMENT, "This AI skill is not allowed to use the conversation privacy mode."),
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
    AGT_CONTENT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The text to check is empty or too long."),
    // ---- 平台 SPI 计划 N2：动作网关与收件箱（设计变更 platform-spi #520–#539） ----
    /** 开关 agent.gateway 关闭：AI 写操作一律拒绝。 */
    AGT_GATEWAY_DISABLED(ErrorCategory.UNAVAILABLE, "AI actions are turned off."),
    /** 动作编码未登记。 */
    AGT_ACTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "The AI action was not found."),
    /** 动作输入不合法或规则校验不通过（details.errors 为原因码）。 */
    AGT_ACTION_INVALID_INPUT(ErrorCategory.INVALID_ARGUMENT, "The AI action input is not valid."),
    /** 动作记录不存在。 */
    AGT_ACTION_RUN_NOT_FOUND(ErrorCategory.NOT_FOUND, "The AI action record was not found."),
    /** 收件箱条目不存在。 */
    AGT_INBOX_ITEM_NOT_FOUND(ErrorCategory.NOT_FOUND, "The inbox item was not found."),
    /** 只建议的条目不能批准执行。 */
    AGT_INBOX_NOT_EXECUTABLE(
            ErrorCategory.BUSINESS_RULE, "This suggestion can't be approved here. Make the change yourself."),
    /** 条目已经处理过（或被别人同时处理）。 */
    AGT_INBOX_ALREADY_DECIDED(ErrorCategory.CONFLICT, "This item has already been handled."),
    /** 动作未生效、已撤销或不可回滚。 */
    AGT_ROLLBACK_NOT_AVAILABLE(ErrorCategory.CONFLICT, "This action can't be undone."),
    /** 对象在动作生效后又被改过，撤销会覆盖别人的修改。 */
    AGT_ROLLBACK_CONFLICT(ErrorCategory.CONFLICT, "The item was changed after this action. Undo it by hand."),
    /** 策略不合法：业务身份未登记、限额键不支持或为负数。 */
    AGT_POLICY_INVALID(ErrorCategory.INVALID_ARGUMENT, "The automation level settings are not valid."),
    /** 策略已被别人修改。 */
    AGT_POLICY_VERSION_CONFLICT(
            ErrorCategory.CONFLICT, "The automation level was changed by someone else. Refresh and try again."),
    // ---- 平台 SPI 计划 N3：读工具（设计变更 platform-spi #550–#569） ----
    /** 读工具不存在。 */
    AGT_TOOL_NOT_FOUND(ErrorCategory.NOT_FOUND, "The AI tool was not found."),
    /** 该角色不能用这个读工具（AI 自动化页「护栏 → 权限」）。 */
    AGT_TOOL_NOT_ALLOWED(ErrorCategory.FORBIDDEN, "This AI role can't use the tool."),
    /** 读工具的入参不合法。 */
    AGT_TOOL_INVALID_INPUT(ErrorCategory.INVALID_ARGUMENT, "The AI tool input is not valid."),
    /** AI1：巡检规则不存在。 */
    AGT_PATROL_RULE_NOT_FOUND(ErrorCategory.NOT_FOUND, "The patrol rule was not found."),
    /** AI1：这条巡检建议没有可转的动作（只提示人去处理）。 */
    AGT_PATROL_NO_SUGGESTED_ACTION(ErrorCategory.BUSINESS_RULE, "This finding has no suggested action to run.");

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
