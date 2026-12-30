package com.yuanyuan.app.site;

import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.TestAccountApi;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 新建或重设中国站测试账号（cn-#157）：从标准输入读两行（手机号、密码），先把号码加进邀约名单，再建账号。重复运行只重设密码。
 * 号码与密码不进日志、不进审计。
 */
public class TestAccountCommand {

    static final String INVITE_PHONES = "site.invite-only.phones";

    private final TestAccountApi accounts;
    private final ConfigAdminApi config;
    private final SysConfig settings;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final String privacyVersion;

    public TestAccountCommand(
            TestAccountApi accounts,
            ConfigAdminApi config,
            SysConfig settings,
            AuditApi audit,
            TransactionTemplate tx,
            String privacyVersion) {
        this.accounts = accounts;
        this.config = config;
        this.settings = settings;
        this.audit = audit;
        this.tx = tx;
        this.privacyVersion = privacyVersion;
    }

    public TestAccountApi.Saved run(BufferedReader in) throws IOException {
        String phone = in.readLine();
        String password = in.readLine();
        if (phone == null || !phone.strip().matches("142\\d{8}") || password == null || password.isBlank()) {
            throw new IllegalArgumentException("expected two lines on stdin: an 11-digit 142 phone number, a password");
        }
        String number = phone.strip();
        // 名单先单独提交：建账号时读的是提交后的参数快照
        tx.executeWithoutResult(s -> invite(number));
        return tx.execute(s -> {
            TestAccountApi.Saved saved =
                    accounts.save(number, password.strip(), LegalVersions.termsVersion(settings), privacyVersion);
            record("user:test-account:save", "USER", String.valueOf(saved.userId()), saved.created());
            return saved;
        });
    }

    private void invite(String number) {
        ConfigAdminApi.SysConfigView current = config.listConfigs().stream()
                .filter(c -> INVITE_PHONES.equals(c.key()))
                .findFirst()
                .orElseThrow();
        String phones = current.value() == null ? "" : current.value().strip();
        if (Arrays.asList(phones.split("[,，;；\\s]+")).contains(number)) {
            return;
        }
        config.updateConfig(new ConfigAdminApi.UpdateConfigCommand(
                INVITE_PHONES, phones.isEmpty() ? number : phones + "," + number, current.version(), 0));
        record(SiteInitService.ACTION_CONFIG, "SYS_CONFIG", INVITE_PHONES, true);
    }

    private void record(String action, String targetType, String targetId, boolean created) {
        audit.record(new AuditApi.AuditRecordCommand(
                "test-account-" + UUID.randomUUID(),
                "SYSTEM",
                0,
                MerchantApi.SELF_SELLER_ID,
                action,
                targetType,
                targetId,
                Map.of("source", "test-account", "created", created),
                "test-account",
                null));
    }
}
