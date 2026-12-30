package com.yuanyuan.common;

/**
 * 错误类别，决定接口层的 HTTP 状态码（映射见“API 与鉴权规范”§3）。领域代码只选类别，不关心 HTTP。
 */
public enum ErrorCategory {
    /** 参数校验失败：400。 */
    INVALID_ARGUMENT(400),
    /** 未登录或会话过期：401。 */
    UNAUTHENTICATED(401),
    /** 无权限：403。 */
    FORBIDDEN(403),
    /** 资源不存在或不属于当前用户：404。 */
    NOT_FOUND(404),
    /** 状态冲突、版本冲突、重复提交中：409。 */
    CONFLICT(409),
    /** 资源曾存在、已永久不可用（如封禁商品的详情页）：410。 */
    GONE(410),
    /** 要上传的文件超过大小上限（买家头像，cn-#160）：413。 */
    PAYLOAD_TOO_LARGE(413),
    /** 要上传的文件类型不支持（买家头像，cn-#160）：415。 */
    UNSUPPORTED_MEDIA(415),
    /** 请求的域名不是本部署服务的站点（中国站设计 §5.3，变更 cn-#4）：421 Misdirected Request。 */
    MISDIRECTED(421),
    /** 小程序 / App 版本低于下限（中国站设计 §5.9 第 4 条，变更 cn-#28）：426 Upgrade Required，客户端提示升级。 */
    UPGRADE_REQUIRED(426),
    /** 业务规则不满足：422。 */
    BUSINESS_RULE(422),
    /** 限流：429。 */
    RATE_LIMITED(429),
    /** 未预期异常：500。 */
    INTERNAL(500),
    /** 外部依赖不可用且无法降级：503。 */
    UNAVAILABLE(503);

    private final int httpStatus;

    ErrorCategory(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
