package com.yuanyuan;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.modulith.Modulithic;

/**
 * 后端应用 shop-app：Spring Modulith 模块化单体。同一镜像按 profile 以 web 或 worker 角色运行
 * （工程与交付规范 §10），另有 migrate 角色只执行 Flyway 迁移后退出（§5）。
 *
 * <p>模块检测策略为 explicitly-annotated：只有带 {@code @ApplicationModule} 的包是应用模块；
 * shop-common、shop-pricing-core 与本包下的 app 装配代码不属于任何模块。
 */
@Modulithic(systemName = "shop")
@SpringBootApplication
public class ShopApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShopApplication.class, args);
    }
}
