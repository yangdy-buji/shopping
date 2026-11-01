package com.yuanyuan.common.web.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 无需登录的接口：管理后台（员工登录、首次绑定 TOTP）放行；买家端（默认即允许游客）用于标注公开浏览接口（如商品详情）。 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface PublicEndpoint {}
