package com.yuanyuan.web.open.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 开放接口的访问声明（/open/** 默认拒绝，未声明的接口返回 403）：
 * {@code public_ = true} 为公开只读（规范、类目搜索）；否则要求 API Key 且持有 scopes 中任一。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface OpenAccess {

    boolean public_() default false;

    String[] scopes() default {};
}
