package com.yuanyuan.app;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * migrate 角色：Flyway 在上下文启动时已执行，这里直接退出（部署前以一次性任务运行；工程与交付规范 §5）。
 */
@Component
@Profile("migrate")
class MigrateRunner implements ApplicationRunner {

    private final ConfigurableApplicationContext context;

    MigrateRunner(ConfigurableApplicationContext context) {
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) {
        System.exit(SpringApplication.exit(context, () -> 0));
    }
}
