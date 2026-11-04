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
    /** 不在手动执行白名单。 */
    CONFIG_JOB_MANUAL_FORBIDDEN(ErrorCategory.INVALID_ARGUMENT, "This job can't be run manually."),
    /** 同一任务已有排队或执行中的手动执行。 */
    CONFIG_JOB_RUN_CONFLICT(ErrorCategory.CONFLICT, "This job is already queued or running.");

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
