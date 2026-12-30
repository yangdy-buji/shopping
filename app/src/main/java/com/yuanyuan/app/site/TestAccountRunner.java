package com.yuanyuan.app.site;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.TestAccountApi;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.support.TransactionTemplate;

/** test-account 角色（cn-#157）：执行 {@link TestAccountCommand} 后退出（成功 0，失败 1），由 {@code scripts/cn/test-account.sh} 调用。 */
@Configuration(proxyBeanMethods = false)
@Profile("test-account")
class TestAccountRunner {

    private static final Logger log = LoggerFactory.getLogger(TestAccountRunner.class);

    @Bean
    TestAccountCommand testAccountCommand(
            TestAccountApi accounts,
            ConfigAdminApi config,
            SysConfig settings,
            AuditApi audit,
            TransactionTemplate tx,
            @Value("${shop.legal.privacy-version}") String privacyVersion) {
        return new TestAccountCommand(accounts, config, settings, audit, tx, privacyVersion);
    }

    @Bean
    ApplicationRunner testAccount(ConfigurableApplicationContext context, TestAccountCommand command) {
        return (ApplicationArguments args) -> {
            int code = 0;
            try {
                TestAccountApi.Saved saved =
                        command.run(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)));
                log.info("test-account {}: user {}", saved.created() ? "created" : "password reset", saved.userId());
            } catch (RuntimeException e) {
                log.error("test-account failed", e);
                code = 1;
            }
            int exitCode = code;
            System.exit(SpringApplication.exit(context, () -> exitCode));
        };
    }
}
