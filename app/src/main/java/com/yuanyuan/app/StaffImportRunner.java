package com.yuanyuan.app;

import com.yuanyuan.user.api.StaffImportApi;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * staff-import 角色（员工迁移到 Passport 的一次性命令，变更 5-#785）：照 migrate 角色的写法，上下文启动后执行
 * {@link StaffImportApi} 的一个子命令并以其退出码退出。步骤见 {@code docs/runbook/passport-staff-login.md}。
 * 测试里用 mock 替换（会 System.exit）。
 */
@Component
@Profile("staff-import")
public class StaffImportRunner implements ApplicationRunner {

    private final ConfigurableApplicationContext context;
    private final StaffImportApi command;

    StaffImportRunner(ConfigurableApplicationContext context, StaffImportApi command) {
        this.context = context;
        this.command = command;
    }

    @Override
    public void run(ApplicationArguments args) {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        int code = command.run(List.of(args.getSourceArgs()), in, System.out);
        System.exit(SpringApplication.exit(context, () -> code));
    }
}
