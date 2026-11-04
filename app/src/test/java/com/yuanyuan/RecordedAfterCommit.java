package com.yuanyuan;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 测试里记录领域事件的监听方法一律用它，不要用普通 {@code @EventListener}（变更 iteration-5 #305）。
 *
 * <p>普通同步监听在发布方事务内执行：记录器先收到事件，业务事务还没提交，测试看到事件立刻读库就读到旧数据。
 * 这个竞态在 FulfillmentFlow、TradeFlow、channel_event 等处反复造成偶发失败。事务结束后再记录，看到事件即可读库。
 * fallbackExecution：事务外发布的事件也要记，否则测试只会表现为超时。
 *
 * <p>用 AFTER_COMPLETION 而不是 AFTER_COMMIT：Spring Modulith 会接管 AFTER_COMMIT 监听器（写一行事件发布登记、给 Bean 套 CGLIB 代理），
 * 记录器的字段经代理读到 null，事件表里也多出测试行。代价：回滚事务里发布的事件也会被记录（与原来的 @EventListener 相同）。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION, fallbackExecution = true)
public @interface RecordedAfterCommit {}
