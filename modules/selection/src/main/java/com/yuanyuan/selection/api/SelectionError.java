package com.yuanyuan.selection.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 智能选品错误码（前缀 SEL_；平台 SPI 计划 X1）。 */
public enum SelectionError implements ErrorCode {
    /** 总开关 selection.enabled 关闭：后台只读，不能改配置、不能导入。 */
    SEL_DISABLED(ErrorCategory.UNAVAILABLE, "Product selection is turned off."),
    /** 来源不存在（没有装配这个提供方）。 */
    SEL_SOURCE_NOT_FOUND(ErrorCategory.NOT_FOUND, "The trend source was not found."),
    /** 启用来源时须确认合规等级。 */
    SEL_SOURCE_COMPLIANCE_UNCONFIRMED(
            ErrorCategory.INVALID_ARGUMENT, "Confirm the compliance class before enabling the source."),
    /** 有授权合同的数据服务商须填合同编号与未过期的到期日。 */
    SEL_SOURCE_CONTRACT_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Enter the contract number and a future expiry date."),
    /** 权重超出范围（0–10）。 */
    SEL_SOURCE_WEIGHT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The weight must be between 0 and 10."),
    /** 配置已被别人修改（版本冲突）。 */
    SEL_SOURCE_VERSION_CONFLICT(
            ErrorCategory.CONFLICT, "The source was changed by someone else. Reload and try again."),
    /** 导入内容为空或没有一行可用。 */
    SEL_IMPORT_INVALID(ErrorCategory.INVALID_ARGUMENT, "No valid rows to import. Each row needs a keyword."),
    /** 导入行数超过上限。 */
    SEL_IMPORT_TOO_LARGE(ErrorCategory.INVALID_ARGUMENT, "Too many rows. Import at most 500 rows at a time.");

    private final ErrorCategory category;
    private final String message;

    SelectionError(ErrorCategory category, String message) {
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
