package com.yuanyuan.common.redis;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Redis 订阅容器不阻止应用启动（变更 iteration-5 #300）。框架的 RedisMessageListenerContainer 在启动阶段建连失败就抛异常，
 * 整个进程退出：Redis 一时连不上，web / worker 就反复崩溃。这里接管容器的启动：先同步试一次（正常情况下时序不变），
 * 失败只记日志，后台按固定间隔重试到成功。订阅只影响会话过期事件与进程内缓存跨实例失效，都能晚一点生效；
 * 真正依赖 Redis 的请求由就绪探针（redis 健康检查）把关。
 */
public class RedisListenerStartup implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RedisListenerStartup.class);

    private final ObjectProvider<RedisMessageListenerContainer> containers;
    private final Duration retryInterval;
    private volatile boolean running;
    private volatile Thread retry;

    public RedisListenerStartup(ObjectProvider<RedisMessageListenerContainer> containers, Duration retryInterval) {
        this.containers = containers;
        this.retryInterval = retryInterval;
    }

    /** 关掉容器的自动启动，改由 {@link RedisListenerStartup} 启动。 */
    public static BeanPostProcessor disableAutoStartup() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof RedisMessageListenerContainer c) {
                    c.setAutoStartup(false);
                }
                return bean;
            }
        };
    }

    @Override
    public void start() {
        running = true;
        List<RedisMessageListenerContainer> pending =
                tryStart(containers.orderedStream().toList());
        if (!pending.isEmpty()) {
            retry = Thread.ofVirtual().name("redis-listener-startup").start(() -> retryUntilStarted(pending));
        }
    }

    private void retryUntilStarted(List<RedisMessageListenerContainer> initial) {
        List<RedisMessageListenerContainer> pending = initial;
        while (running && !pending.isEmpty()) {
            try {
                Thread.sleep(retryInterval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            pending = tryStart(pending);
        }
        if (pending.isEmpty()) {
            log.info("redis listener containers started");
        }
    }

    /** 返回还没启动的容器。 */
    private List<RedisMessageListenerContainer> tryStart(List<RedisMessageListenerContainer> list) {
        List<RedisMessageListenerContainer> failed = new ArrayList<>();
        for (RedisMessageListenerContainer c : list) {
            try {
                c.start();
            } catch (RuntimeException e) {
                failed.add(c);
                log.warn(
                        "redis listener container not started, retrying in {}: {}",
                        retryInterval,
                        e.getClass().getSimpleName());
                // 容器停留在“准备监听”状态时，下一次 start 只会等上一次失败的结果
                stopQuietly(c);
            }
        }
        return failed;
    }

    private static void stopQuietly(RedisMessageListenerContainer c) {
        try {
            c.stop();
        } catch (RuntimeException e) {
            log.debug("redis listener container stop failed: {}", e.getClass().getSimpleName());
        }
    }

    @Override
    public void stop() {
        running = false;
        Thread t = retry;
        if (t != null) {
            t.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
