package com.yuanyuan.web.b2b;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 接口受哪个功能开关控制：关着时 404 COMMON_NOT_FOUND，先于登录校验（{@link B2bAccess}）。 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@interface B2bFeature {

    String value();
}
