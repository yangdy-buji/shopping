package com.yuanyuan.common.web.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** B2B 贸易站须登录的接口（采购商联系人会话；未标注的 /api/b2b 接口允许匿名，如配置、询盘、聊天）。 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface B2bContactOnly {}
