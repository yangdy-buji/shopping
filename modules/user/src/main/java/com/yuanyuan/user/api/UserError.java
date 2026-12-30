package com.yuanyuan.user.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 用户模块错误码（前缀 USER_，认证子前缀 AUTH_）。message 是面向用户的英文文案。 */
public enum UserError implements ErrorCode {
    AUTH_OTP_COOLDOWN(ErrorCategory.RATE_LIMITED, "Please wait a moment before requesting another code."),
    AUTH_OTP_INVALID(ErrorCategory.BUSINESS_RULE, "That code isn't right. Please check and try again."),
    AUTH_OTP_EXPIRED(ErrorCategory.BUSINESS_RULE, "That code has expired. Please request a new one."),
    AUTH_OTP_SEND_FAILED(
            ErrorCategory.UNAVAILABLE, "We couldn't send your code right now. Please try again in a moment."),
    AUTH_OTP_TOO_MANY_ATTEMPTS(ErrorCategory.BUSINESS_RULE, "Too many incorrect attempts. Please request a new code."),
    AUTH_ACCOUNT_UNAVAILABLE(ErrorCategory.FORBIDDEN, "This account can't be used. Please contact support."),
    AUTH_SOCIAL_BIND_EXPIRED(
            ErrorCategory.BUSINESS_RULE, "This sign-in link has expired. Please try signing in again."),
    AUTH_LOGIN_FAILED(ErrorCategory.UNAUTHENTICATED, "Incorrect email, password or verification code."),
    AUTH_MFA_ENROLL_EXPIRED(ErrorCategory.BUSINESS_RULE, "The setup session has expired. Please sign in again."),
    AUTH_PASSWORD_TOO_WEAK(ErrorCategory.INVALID_ARGUMENT, "Use at least 12 characters for your password."),
    AUTH_SESSION_NOT_FOUND(ErrorCategory.NOT_FOUND, "That session was not found."),
    /** 本站点没有开放这种登录方式（站点参数 shop.auth.login-methods，中国站 cn-#27）。 */
    AUTH_LOGIN_METHOD_DISABLED(ErrorCategory.FORBIDDEN, "This sign-in method isn't available here."),
    /** 手机号所在账号已绑定另一个微信，或该微信已属于别的账号（中国站 cn-#28）：不替换，提示换号或联系客服。 */
    AUTH_WECHAT_ALREADY_BOUND(
            ErrorCategory.CONFLICT,
            "This WeChat account is linked to another account, or this account is already linked to a different WeChat account."),
    /** 新注册没有勾选“同意用户协议与隐私政策、确认已年满十四周岁”（中国站 cn-#63）：不建账号、验证码不消耗。 */
    AUTH_SIGNUP_AGREEMENT_REQUIRED(
            ErrorCategory.INVALID_ARGUMENT,
            "Please agree to the Terms of Use and Privacy Policy and confirm you are 14 or older."),
    /** 微信接口失败或授权码无效（中国站 cn-#28）。 */
    AUTH_WECHAT_FAILED(ErrorCategory.UNAVAILABLE, "We couldn't sign you in with WeChat. Please try again."),
    /** 支付宝接口失败、授权码无效或应答验签不通过（中国站 cn-#122）。 */
    AUTH_ALIPAY_FAILED(ErrorCategory.UNAVAILABLE, "We couldn't sign you in with Alipay. Please try again."),
    /** 账号已绑定另一个支付宝，或该支付宝已属于别的账号（中国站 cn-#122）：不替换，先解绑。 */
    AUTH_ALIPAY_ALREADY_BOUND(
            ErrorCategory.CONFLICT, "This account or this Alipay account is already linked to a different one."),
    /** 邀约内测（cn-#108）：没受邀的手机号不能注册，也不发短信。 */
    AUTH_INVITE_ONLY(
            ErrorCategory.BUSINESS_RULE,
            "Sign-up is by invitation only for now. Email us at the address at the bottom of the page to request one."),
    // ---- 中国站注册登录分离（cn-#97） ----
    /** 注册时手机号已有账号：不发短信，引导登录。 */
    AUTH_PHONE_REGISTERED(ErrorCategory.CONFLICT, "This phone number is already registered. Please sign in."),
    /** 短信登录或找回密码时手机号没有账号：不发短信，引导注册。 */
    AUTH_PHONE_NOT_REGISTERED(
            ErrorCategory.BUSINESS_RULE, "This phone number isn't registered yet. Please create an account first."),
    /** 密码登录失败：未注册、没设密码与密码错误同一文案。 */
    AUTH_PHONE_LOGIN_FAILED(ErrorCategory.BUSINESS_RULE, "Incorrect phone number or password."),
    AUTH_PASSWORD_LOCKED(
            ErrorCategory.RATE_LIMITED,
            "Too many incorrect passwords. Try again in 15 minutes, or sign in with a text message code."),
    AUTH_PASSWORD_INCORRECT(ErrorCategory.BUSINESS_RULE, "Your current password isn't right."),
    /** 买家密码不合规则（variant 见 BuyerPasswordRules.Problem）。 */
    AUTH_PASSWORD_RULES(
            ErrorCategory.INVALID_ARGUMENT, "Use 8 to 64 characters with at least one letter and one number."),
    /** 同一手机号的短信条数到上限。 */
    AUTH_SMS_LIMIT(
            ErrorCategory.RATE_LIMITED, "Too many codes were sent to this phone number. Please try again later."),
    /** 全站当天短信到上限。 */
    AUTH_SMS_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE,
            "Text message codes aren't available right now. Please try another way to sign in."),
    // ---- 通行密钥登录（cn-#152） ----
    /** 登录没通过：没有这个通行密钥、已删除、签名或来源不对都是同一文案。 */
    AUTH_PASSKEY_FAILED(
            ErrorCategory.BUSINESS_RULE,
            "We couldn't sign you in with your fingerprint or face. Please sign in another way."),
    /** 挑战过期、已用过或不是这个浏览器发起的。 */
    AUTH_PASSKEY_EXPIRED(ErrorCategory.BUSINESS_RULE, "That took too long. Please try again."),
    /** 开通时设备返回的内容没通过校验。 */
    AUTH_PASSKEY_INVALID(ErrorCategory.BUSINESS_RULE, "We couldn't turn this on for your device. Please try again."),
    /** 开通、删除前要先用短信验证码确认是本人。 */
    AUTH_PASSKEY_VERIFY_REQUIRED(
            ErrorCategory.FORBIDDEN, "Please confirm it's you with a text message code before making this change."),
    AUTH_PASSKEY_EXISTS(ErrorCategory.CONFLICT, "Fingerprint or face sign-in is already on for this device."),
    AUTH_PASSKEY_LIMIT(
            ErrorCategory.BUSINESS_RULE,
            "You've reached the limit for devices with fingerprint or face sign-in. Remove one first."),
    AUTH_PASSKEY_NOT_FOUND(ErrorCategory.NOT_FOUND, "That device was already removed."),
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
    USER_PRIVACY_REQUEST_INVALID(ErrorCategory.INVALID_ARGUMENT, "Please choose a valid request type."),
    // ---- 一期收尾 A1 / A2（设计变更 iteration-4 #305–#309、#314–#318） ----
    PRIVACY_REQUEST_NOT_FOUND(ErrorCategory.NOT_FOUND, "Privacy request not found."),
    /** 状态不允许该操作（已完成 / 已驳回的请求不能再处理）。 */
    PRIVACY_REQUEST_STATE(ErrorCategory.CONFLICT, "This privacy request can't be changed in its current status."),
    PRIVACY_ALREADY_EXTENDED(ErrorCategory.CONFLICT, "This request has already been extended once."),
    PRIVACY_TASKS_PENDING(ErrorCategory.CONFLICT, "Some modules have not finished processing this request yet."),
    PRIVACY_EXPORT_UNAVAILABLE(ErrorCategory.NOT_FOUND, "This data download is not available."),
    PRIVACY_HOLD_NOT_FOUND(ErrorCategory.NOT_FOUND, "Legal hold not found."),
    PRIVACY_INPUT_INVALID(ErrorCategory.INVALID_ARGUMENT, "Please check the request details."),
    /** 敏感操作（改邮箱、注销）要求 15 分钟内登录或重新验证。 */
    AUTH_REAUTH_REQUIRED(ErrorCategory.UNAUTHENTICATED, "For your security, please sign in again to continue."),
    /** 有未完结的订单或售后时不能注销。 */
    USER_CLOSURE_BLOCKED(
            ErrorCategory.BUSINESS_RULE,
            "You have orders or returns in progress. You can close your account after they are completed."),
    USER_EMAIL_CHANGE_INVALID(ErrorCategory.BUSINESS_RULE, "This email change request is invalid or has expired."),
    USER_EMAIL_TAKEN(ErrorCategory.CONFLICT, "That email address can't be used. Please choose another one."),
    // ---- 切片 U1 买家资产（变更 iteration-5 #208、#209） ----
    USER_FAVORITE_LIMIT(ErrorCategory.BUSINESS_RULE, "You can save up to 1,000 items. Remove some to add more."),
    USER_STOCK_ALERT_LIMIT(ErrorCategory.BUSINESS_RULE, "You can watch up to 200 items. Remove some to add more."),
    USER_STOCK_ALERT_NOT_AVAILABLE(
            ErrorCategory.BUSINESS_RULE, "This item is in stock now, or can't be watched. Please refresh the page."),
    // ---- 买家资料与封禁（变更 iteration-5 #700–#709） ----
    /** 资料不合规（昵称为空、过长或含不可见字符；variant 见 BuyerProfileRules.NicknameProblem）。 */
    USER_PROFILE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Please enter a valid name."),
    /** 头像上传（cn-#160）：类型不是 JPEG / PNG / WebP。 */
    USER_AVATAR_TYPE_UNSUPPORTED(ErrorCategory.UNSUPPORTED_MEDIA, "Use a JPEG, PNG or WebP image."),
    /** 头像上传（cn-#160）：超过 2 MB。 */
    USER_AVATAR_TOO_LARGE(ErrorCategory.PAYLOAD_TOO_LARGE, "Your photo can be up to 2 MB."),
    USER_AVATAR_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "Photo upload isn't available right now. Please try again in a moment."),
    /** 封禁 / 解封时状态不符（已注销不能封禁、未封禁不能解封）；版本已变用 COMMON_CONFLICT（变更 iteration-5 #750）。 */
    USER_BUYER_STATUS_CONFLICT(
            ErrorCategory.CONFLICT, "This account can't be changed in its current status. Refresh and try again."),
    /** 封禁 / 解封原因必填，最多 255 个字符。 */
    USER_BAN_REASON_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Enter a reason of 255 characters or fewer."),
    // ---- 员工身份接入 Passport（变更 5-#785） ----
    /** PASSPORT 模式下员工账号与角色在 Passport 管理，本地写操作拒绝（应急账号的本地重置除外）。 */
    USER_MANAGED_BY_PASSPORT(
            ErrorCategory.CONFLICT, "Staff accounts and roles are managed in Passport. Make this change there."),
    /** Passport 成员的邮箱属于另一个已关联 Passport 的本地账号：拒绝，不覆盖原账号（规格 §7.3，Review Focus 5）。 */
    USER_STAFF_SUBJECT_CONFLICT(
            ErrorCategory.CONFLICT,
            "This email is already linked to another staff account. Please contact an administrator."),
    /** 会员标：定义不可用、不适用于会员、过期时间无效或超过上限（变更 iteration-5 #1056）。 */
    USER_TAG_NOT_ALLOWED(ErrorCategory.BUSINESS_RULE, "This tag can't be applied to this customer."),
    /** Passport 不可用（网络、超时、非 2xx）：依赖实时 Passport 数据的后台接口返回 503。 */
    USER_PASSPORT_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "Passport is unavailable right now. Please try again in a moment.");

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
