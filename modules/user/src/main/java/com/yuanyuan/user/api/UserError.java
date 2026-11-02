package com.yuanyuan.user.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 用户模块错误码（前缀 USER_，认证子前缀 AUTH_）。message 是面向用户的英文文案。 */
public enum UserError implements ErrorCode {
    AUTH_OTP_COOLDOWN(ErrorCategory.RATE_LIMITED, "Please wait a moment before requesting another code."),
    AUTH_OTP_INVALID(ErrorCategory.BUSINESS_RULE, "That code isn't right. Please check and try again."),
    AUTH_OTP_EXPIRED(ErrorCategory.BUSINESS_RULE, "That code has expired. Please request a new one."),
    AUTH_OTP_TOO_MANY_ATTEMPTS(ErrorCategory.BUSINESS_RULE, "Too many incorrect attempts. Please request a new code."),
    AUTH_ACCOUNT_UNAVAILABLE(ErrorCategory.FORBIDDEN, "This account can't be used. Please contact support."),
    AUTH_SOCIAL_BIND_EXPIRED(
            ErrorCategory.BUSINESS_RULE, "This sign-in link has expired. Please try signing in again."),
    AUTH_LOGIN_FAILED(ErrorCategory.UNAUTHENTICATED, "Incorrect email, password or verification code."),
    AUTH_MFA_ENROLL_EXPIRED(ErrorCategory.BUSINESS_RULE, "The setup session has expired. Please sign in again."),
    AUTH_PASSWORD_TOO_WEAK(ErrorCategory.INVALID_ARGUMENT, "Use at least 12 characters for your password."),
    AUTH_SESSION_NOT_FOUND(ErrorCategory.NOT_FOUND, "That session was not found."),
    USER_ADDRESS_NOT_FOUND(ErrorCategory.NOT_FOUND, "That address was not found."),
    USER_ADDRESS_LIMIT(ErrorCategory.BUSINESS_RULE, "You can save up to 20 addresses."),
    USER_ADMIN_EMAIL_TAKEN(ErrorCategory.CONFLICT, "An account with this email already exists."),
    USER_ROLE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Role not found."),
    USER_ADMIN_NOT_FOUND(ErrorCategory.NOT_FOUND, "Account not found."),
    USER_API_KEY_NOT_FOUND(ErrorCategory.NOT_FOUND, "API key not found."),
    USER_API_KEY_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "Choose a name, at least one known scope and a future expiry date."),
    USER_API_KEY_NOT_ACTIVE(ErrorCategory.CONFLICT, "Only active API keys can be rotated."),
    /** 风控 CHALLENGE 且人机验证未启用（迭代 2）时由调用方抛出：等同限流，稍后再试（设计变更 #72）。 */
    RISK_CHALLENGE_REQUIRED(ErrorCategory.RATE_LIMITED, "Too many attempts. Please try again later."),
    /** 风控 BLOCK：通用文案，不透露命中的名单或规则。 */
    RISK_BLOCKED(ErrorCategory.FORBIDDEN, "We can't complete this request. Please contact support."),
    RISK_BLOCK_NOT_FOUND(ErrorCategory.NOT_FOUND, "Blocklist entry not found."),
    RISK_BLOCK_INVALID(ErrorCategory.INVALID_ARGUMENT, "Enter a valid value and a reason for this blocklist type."),
    RISK_CONFIG_INVALID(ErrorCategory.INVALID_ARGUMENT, "Unknown setting or invalid value."),
    /** 访问、删除、更正、导出须先登录（登录即邮箱验证码验证身份）；游客只能提交退出出售 / 共享。 */
    USER_PRIVACY_SIGN_IN_REQUIRED(
            ErrorCategory.UNAUTHENTICATED,
            "Please sign in so we can verify your identity before submitting this request."),
    USER_PRIVACY_REQUEST_INVALID(ErrorCategory.INVALID_ARGUMENT, "Please choose a valid request type.");

    private final ErrorCategory category;
    private final String message;

    UserError(ErrorCategory category, String message) {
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
