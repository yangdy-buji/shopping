package com.yuanyuan.common;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 业务异常。领域代码只抛本异常，由接口模块的全局异常处理器统一转为错误体与 HTTP 状态码（“API 与鉴权规范”§3）。
 *
 * <p>message 是可直接展示给用户的英文文案，不得包含个人信息、SQL 或堆栈；details 可携带字段级错误或最新视图。
 *
 * <p>提示文案 I18N（设计变更 iteration-4 #230–#239）：异常可携带资源 key 与参数（{@link #messageKey()} /
 * {@link #messageArgs()}），接口层按请求 Locale 从 {@code i18n/messages*.properties} 解析；{@link #getMessage()} 始终是英文兜底。
 * <ul>
 *   <li>{@link #BizException(ErrorCode)}、或显式文案恰好等于 {@link ErrorCode#defaultMessage()}：隐式 key = 错误码</li>
 *   <li>{@link #BizException(ErrorCode, MessageText)}：显式 key 与参数，英文取基础资源文件，缺失时为错误码默认文案</li>
 *   <li>其余带自定义文案的构造器：无 key，接口层原样返回该文案（第二阶段逐模块改为 key）</li>
 * </ul>
 */
public class BizException extends RuntimeException {

    private final String code;
    private final ErrorCategory category;
    private final transient Map<String, Object> details;
    private final transient ErrorCode errorCode;
    private final String messageKey;
    private final List<String> messageArgs;

    /** 总纲 §11 的原始签名；类别默认为业务规则不满足（422）。新代码优先使用 {@link ErrorCode} 版本。 */
    public BizException(String code, String message) {
        this(code, ErrorCategory.BUSINESS_RULE, message, Map.of(), null);
    }

    public BizException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage());
    }

    public BizException(ErrorCode errorCode, String message) {
        this(errorCode, message, Map.of(), null);
    }

    public BizException(ErrorCode errorCode, String message, Map<String, Object> details) {
        this(errorCode, message, details, null);
    }

    public BizException(ErrorCode errorCode, String message, Throwable cause) {
        this(errorCode, message, Map.of(), cause);
    }

    /** 带资源 key 与参数的文案（参数不得含个人信息）。 */
    public BizException(ErrorCode errorCode, MessageText text) {
        this(errorCode, text, Map.of());
    }

    public BizException(ErrorCode errorCode, MessageText text, Map<String, Object> details) {
        this(errorCode, text, details, null);
    }

    /** 带资源 key 与参数的文案并保留原因（第二阶段 Y 组：渠道调用失败等包装底层异常的场景）。 */
    public BizException(ErrorCode errorCode, MessageText text, Throwable cause) {
        this(errorCode, text, Map.of(), cause);
    }

    private BizException(ErrorCode errorCode, MessageText text, Map<String, Object> details, Throwable cause) {
        this(
                errorCode.code(),
                errorCode.category(),
                DefaultMessages.find(Objects.requireNonNull(text, "text")).orElse(errorCode.defaultMessage()),
                details,
                cause,
                errorCode,
                text.key(),
                text.args());
    }

    private BizException(ErrorCode errorCode, String message, Map<String, Object> details, Throwable cause) {
        this(
                errorCode.code(),
                errorCode.category(),
                message,
                details,
                cause,
                errorCode,
                Objects.equals(message, errorCode.defaultMessage()) ? errorCode.code() : null,
                List.of());
    }

    protected BizException(
            String code, ErrorCategory category, String message, Map<String, Object> details, Throwable cause) {
        this(code, category, message, details, cause, null, null, List.of());
    }

    private BizException(
            String code,
            ErrorCategory category,
            String message,
            Map<String, Object> details,
            Throwable cause,
            ErrorCode errorCode,
            String messageKey,
            List<String> messageArgs) {
        super(message, cause);
        this.code = Objects.requireNonNull(code, "code");
        this.category = Objects.requireNonNull(category, "category");
        this.details = details == null ? Map.of() : Map.copyOf(details);
        this.errorCode = errorCode;
        this.messageKey = messageKey;
        this.messageArgs = messageArgs == null ? List.of() : List.copyOf(messageArgs);
    }

    /** 同一错误（码、类别、文案 key 与参数、英文兜底、原因）换一组 details，用于接口层改写 details（如最新结果转组件树）。 */
    public BizException withDetails(Map<String, Object> newDetails) {
        BizException copy = new BizException(
                code, category, getMessage(), newDetails, getCause(), errorCode, messageKey, messageArgs);
        copy.setStackTrace(getStackTrace());
        return copy;
    }

    public String code() {
        return code;
    }

    public ErrorCategory category() {
        return category;
    }

    public Map<String, Object> details() {
        return details;
    }

    /** 登记的错误码（用旧签名 {@code (String code, String message)} 构造时为 null）。 */
    public ErrorCode errorCode() {
        return errorCode;
    }

    /** 文案资源 key；null 表示只有 {@link #getMessage()} 的固定英文文案。 */
    public String messageKey() {
        return messageKey;
    }

    /** 文案参数（已转字符串，不含个人信息）。 */
    public List<String> messageArgs() {
        return messageArgs;
    }
}
