package com.yuanyuan.user.application;

import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.infrastructure.RbacMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 启动时：把代码中的权限点目录同步到 permission 表；没有任何员工账号且配置了初始管理员时创建之
 * （shop.bootstrap.admin-email / admin-password，只在首次部署使用，之后在“系统设置 / 员工账号”管理）。
 */
@Component
@Profile("web")
class UserStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(UserStartup.class);

    private final RbacMapper rbac;
    private final AdminAccountService accounts;
    private final String bootstrapEmail;
    private final String bootstrapPassword;

    UserStartup(
            RbacMapper rbac,
            AdminAccountService accounts,
            @Value("${shop.bootstrap.admin-email:}") String bootstrapEmail,
            @Value("${shop.bootstrap.admin-password:}") String bootstrapPassword) {
        this.rbac = rbac;
        this.accounts = accounts;
        this.bootstrapEmail = bootstrapEmail;
        this.bootstrapPassword = bootstrapPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (Permissions.Definition d : Permissions.ALL) {
            rbac.upsertPermission(d.code(), d.name(), d.sensitive());
        }
        if (!bootstrapEmail.isBlank()
                && !bootstrapPassword.isBlank()
                && accounts.bootstrapIfEmpty(bootstrapEmail, bootstrapPassword, "Administrator")) {
            log.info("bootstrap administrator created; enroll TOTP at first sign-in");
        }
    }
}
