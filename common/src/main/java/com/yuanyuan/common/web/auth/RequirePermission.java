package com.yuanyuan.common.web.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 管理后台接口的权限点（API 与鉴权规范 §8）：员工须持有其中任一权限点。
 * /api/admin 下未声明 {@link RequirePermission}、{@link StaffOnly} 或 {@link PublicEndpoint} 的接口一律拒绝。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePermission {
    String[] value();
}
