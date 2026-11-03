package com.yuanyuan.common.event;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 不参与 {@link TransientLockRetryInterceptor} 的死锁 / 锁超时整段重跑。
 *
 * <p>重跑会把监听器方法从头再执行一遍：上一次的数据库写入已整体回滚，但同步调用的外部渠道（发信、税务、面单、退款等）
 * 已经生效。外部调用尚不按业务幂等键去重的监听器标注本注解（方法或类），失败后照常抛出，交给事件发布登记定期重投
 * （迭代 4 review 跟进 C，设计变更 iteration-4 #191）。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface NoLockRetry {}
