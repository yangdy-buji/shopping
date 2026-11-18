package com.yuanyuan.config.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 平台配置错误码（前缀 CONFIG_；一期收尾切片 F，变更 iteration-4 #396）。文案在 common-core i18n/messages.properties。 */
public enum ConfigError implements ErrorCode {
    /** 参数或开关未登记（只能修改迁移预置的键，不能在后台新建）。 */
    CONFIG_KEY_NOT_FOUND(ErrorCategory.NOT_FOUND, "This setting does not exist."),
    /** 值与登记的类型不符（变体见 CONFIG_VALUE_INVALID.*）。 */
    CONFIG_VALUE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The value does not match the setting type."),
    /** 版本已变化（他人已修改）。 */
    CONFIG_VERSION_CONFLICT(ErrorCategory.CONFLICT, "This setting was changed by someone else. Refresh and try again."),
    /** 定时任务未登记（变更 iteration-5 #240）。 */
    CONFIG_JOB_NOT_FOUND(ErrorCategory.NOT_FOUND, "This job does not exist."),
    CONFIG_JOB_REPLAY_UNSUPPORTED(ErrorCategory.INVALID_ARGUMENT, "This job does not support replay by order number."),
    /** 不在手动执行白名单。 */
    CONFIG_JOB_MANUAL_FORBIDDEN(ErrorCategory.INVALID_ARGUMENT, "This job can't be run manually."),
    /** 同一任务已有排队或执行中的手动执行。 */
    CONFIG_JOB_RUN_CONFLICT(ErrorCategory.CONFLICT, "This job is already queued or running."),
    /** 扩展定义不存在（功能收尾 C，变更 iteration-5 #350）。 */
    CONFIG_EXT_NOT_FOUND(ErrorCategory.NOT_FOUND, "This tag definition does not exist."),
    /** 定义内容不合法（变体见 CONFIG_EXT_INVALID.*）。 */
    CONFIG_EXT_INVALID(ErrorCategory.INVALID_ARGUMENT, "This tag definition is not valid."),
    /** 当前状态不允许此操作。 */
    CONFIG_EXT_ILLEGAL_STATE(ErrorCategory.CONFLICT, "This tag definition can't do that in its current status."),
    /** 双人复核：提交人不能自己复核。 */
    CONFIG_EXT_SAME_REVIEWER(ErrorCategory.CONFLICT, "Someone else must review a capability change."),
    /** 实例值不合法（变体见 CONFIG_EXT_VALUE_INVALID.*）。 */
    CONFIG_EXT_VALUE_INVALID(ErrorCategory.INVALID_ARGUMENT, "This value is not valid for the tag."),
    /** 业务身份已停用，不能再产生新订单（平台 SPI 计划 A2，变更 platform-spi #6）。 */
    CONFIG_BIZ_IDENTITY_DISABLED(ErrorCategory.CONFLICT, "This business line isn't accepting new orders."),
    /** 业务身份不存在（平台 SPI 计划 R6，变更 platform-spi #276）。 */
    CONFIG_BIZ_IDENTITY_NOT_FOUND(ErrorCategory.NOT_FOUND, "This business identity does not exist."),
    /** 新增的编码或名称不合法（变体见 CONFIG_BIZ_IDENTITY_INVALID.*）。 */
    CONFIG_BIZ_IDENTITY_INVALID(ErrorCategory.INVALID_ARGUMENT, "This business identity is not valid."),
    /** 编码已登记。 */
    CONFIG_BIZ_IDENTITY_EXISTS(ErrorCategory.CONFLICT, "This business identity already exists."),
    /** 当前状态不允许（变体：父身份已停用、还有启用中的子身份）。 */
    CONFIG_BIZ_IDENTITY_ILLEGAL_STATE(ErrorCategory.CONFLICT, "This business identity can't do that right now.");

    private final ErrorCategory category;
    private final String message;

    ConfigError(ErrorCategory category, String message) {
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
