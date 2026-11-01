package com.yuanyuan.app.id;

import java.net.InetAddress;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 雪花 id 生成器装配（web / worker 角色；migrate 角色不发号）。
 * 租约 10 分钟、每分钟续约；超过 9 分钟没续约成功即停止发号（留 1 分钟余量给时钟误差与续约耗时）。
 */
@Configuration(proxyBeanMethods = false)
@Profile("!migrate")
public class IdGeneratorConfiguration {

    @Bean
    LeasedIdGenerator idGenerator(
            JdbcClient jdbc,
            @Value("${shop.id.lease-duration:PT10M}") Duration leaseDuration,
            @Value("${shop.id.renew-interval:PT1M}") Duration renewInterval) {
        String instance = hostName() + "/" + UUID.randomUUID().toString().substring(0, 8);
        Duration safetyWindow = leaseDuration.minus(renewInterval);
        return new LeasedIdGenerator(
                new WorkerIdLease(jdbc, instance, leaseDuration),
                renewInterval.toNanos(),
                safetyWindow.toNanos(),
                System::nanoTime);
    }

    private static String hostName() {
        String env = System.getenv("HOSTNAME");
        if (env != null && !env.isBlank()) {
            return env;
        }
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
