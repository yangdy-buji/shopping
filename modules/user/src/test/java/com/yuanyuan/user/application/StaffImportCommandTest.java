package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffImportApi;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** clear-local-mfa 在 LOCAL 模式下拒绝（清空 TOTP 会让持有密码的人重新绑定验证器），不碰库、不写审计。 */
class StaffImportCommandTest {

    @Test
    void clearLocalMfaRefusedInLocalMode() {
        JdbcClient jdbc = mock(JdbcClient.class);
        AuditApi audit = mock(AuditApi.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        StaffImportCommand command = new StaffImportCommand(
                jdbc,
                mock(AdminPermissions.class),
                mock(SecretCipher.class),
                mock(PassportApi.class),
                new StaffAuthProperties(StaffMode.LOCAL, new StaffAuthProperties.BreakGlass()),
                JsonMapper.builder().build(),
                Clock.systemUTC(),
                audit,
                transactions,
                "target/staff-import-unit");
        ByteArrayOutputStream buf = new ByteArrayOutputStream();

        int code = command.run(
                List.of("--clear-local-mfa", "--confirm=CLEAR", "--force-window"),
                new BufferedReader(new StringReader("")),
                new PrintStream(buf, true, StandardCharsets.UTF_8));

        assertThat(code).isEqualTo(StaffImportApi.FAILED);
        assertThat(buf.toString(StandardCharsets.UTF_8)).contains("not PASSPORT");
        verifyNoInteractions(jdbc, audit, transactions);
    }

    StaffImportCommand command(StaffMode mode, JdbcClient jdbc, PassportApi passport, AuditApi audit) {
        return new StaffImportCommand(
                jdbc,
                mock(AdminPermissions.class),
                mock(SecretCipher.class),
                passport,
                new StaffAuthProperties(mode, new StaffAuthProperties.BreakGlass()),
                JsonMapper.builder().build(),
                Clock.systemUTC(),
                audit,
                mock(PlatformTransactionManager.class),
                "target/staff-import-unit");
    }

    @Test
    void executeAfterCutoverRequiresExplicitFlag() {
        // M7：切换后再 --execute 会用本地冻结的快照覆盖 Passport 侧的角色与状态变更，并重置 30 天回滚窗口
        JdbcClient jdbc = mock(JdbcClient.class);
        PassportApi passport = mock(PassportApi.class);
        AuditApi audit = mock(AuditApi.class);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();

        int code = command(StaffMode.PASSPORT, jdbc, passport, audit)
                .run(
                        List.of("--execute"),
                        new BufferedReader(new StringReader("")),
                        new PrintStream(buf, true, StandardCharsets.UTF_8));

        assertThat(code).isEqualTo(StaffImportApi.USAGE);
        assertThat(buf.toString(StandardCharsets.UTF_8))
                .contains("--allow-post-cutover")
                .contains("overwrite")
                .contains("30-day");
        verifyNoInteractions(jdbc, passport, audit);
    }
}
