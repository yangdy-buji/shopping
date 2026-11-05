package com.yuanyuan.common.ext;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 扩展点接口的声明：策略与降级写在扩展点上，调用处不传（同一扩展点不会因调用处不同而语义不同）。执行器按这里校验调用方式。
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ExtensionPointSpec {
    ExecutionPolicy policy();

    FailureMode onFailure();
}
