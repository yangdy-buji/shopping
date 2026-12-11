package com.yuanyuan.user.application;

import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.user.api.PassportApi.Decision;
import com.yuanyuan.user.api.PassportApi.ImportAccount;
import com.yuanyuan.user.api.PassportApi.ImportRequest;
import com.yuanyuan.user.api.PassportApi.ImportRole;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.PresetRoles;
import com.yuanyuan.user.domain.PresetRoles.PresetRole;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 本地员工数据与决定文件：组装发给 Passport 的导入请求。 */
@Component
@Profile("staff-import")
class StaffImportSource {

    /** Passport 影子账号的占位哈希（Global Constraints）。 */
    static final String SHADOW_HASH = "!passport";

    private final JdbcClient jdbc;
    private final AdminPermissions permissions;
    private final SecretCipher cipher;

    StaffImportSource(JdbcClient jdbc, AdminPermissions permissions, SecretCipher cipher) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.cipher = cipher;
    }

    record LocalRole(long id, String name, List<String> permissions) {}

    record LocalAccount(
            long id,
            String email,
            String name,
            String status,
            boolean mustChangePassword,
            String passwordHash,
            byte[] mfaSecretEnc,
            String idpSubject) {}

    record Snapshot(List<LocalRole> roles, List<LocalAccount> accounts, int breakGlassExcluded, int shadowExcluded) {}

    Snapshot snapshot() {
        List<LocalRole> roles = jdbc.sql("SELECT id, name, permissions FROM admin_role ORDER BY id")
                .query((rs, n) -> new LocalRole(
                        rs.getLong("id"), rs.getString("name"), permissions.parse(rs.getString("permissions"))))
                .list();
        int breakGlass = jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE break_glass = 1")
                .query(Integer.class)
                .single();
        List<LocalAccount> all = jdbc.sql("""
                        SELECT id, login_email, name, status, must_change_password, password_hash, mfa_secret_enc,
                               idp_subject
                        FROM admin_account WHERE break_glass = 0 ORDER BY id""")
                .query((rs, n) -> new LocalAccount(
                        rs.getLong("id"),
                        rs.getString("login_email"),
                        rs.getString("name"),
                        rs.getString("status"),
                        rs.getBoolean("must_change_password"),
                        rs.getString("password_hash"),
                        rs.getBytes("mfa_secret_enc"),
                        rs.getString("idp_subject")))
                .list();
        int shadow = 0;
        List<LocalAccount> accounts = new ArrayList<>();
        for (LocalAccount a : all) {
            if (SHADOW_HASH.equals(a.passwordHash())) {
                shadow++;
            } else {
                accounts.add(a);
            }
        }
        return new Snapshot(roles, accounts, breakGlass, shadow);
    }

    private static Map<String, String> presetIds() {
        Map<String, String> ids = new LinkedHashMap<>();
        for (PresetRole p : PresetRoles.ALL) {
            ids.put(String.valueOf(p.localId()), p.key());
        }
        return ids;
    }

    /**
     * 组装导入请求。withSecrets 为 false 时不带密码哈希与 TOTP 密钥（只为取名单的试运行，如 send-activations）；
     * withAccounts 为 false 时 accounts 为空（只要角色映射与预设差异）。
     */
    ImportRequest request(Snapshot s, List<Decision> decisions, boolean withAccounts, boolean withSecrets) {
        List<ImportRole> roles = s.roles().stream()
                .map(r -> new ImportRole(r.id(), r.name(), r.permissions()))
                .toList();
        List<ImportAccount> accounts = new ArrayList<>();
        if (withAccounts) {
            for (LocalAccount a : s.accounts()) {
                String totp = withSecrets && a.mfaSecretEnc() != null
                        ? new String(cipher.decrypt(a.mfaSecretEnc()), StandardCharsets.UTF_8)
                        : null;
                accounts.add(new ImportAccount(
                        String.valueOf(a.id()),
                        a.email(),
                        a.name(),
                        AdminStatus.ACTIVE.is(a.status()),
                        a.mustChangePassword(),
                        withSecrets ? a.passwordHash() : null,
                        totp,
                        roleIdsOf(a.id()),
                        List.copyOf(permissions.resolve(a.id()))));
            }
        }
        return new ImportRequest(roles, presetIds(), accounts, decisions);
    }

    List<Long> roleIdsOf(long accountId) {
        return jdbc.sql("SELECT role_id FROM admin_account_role WHERE account_id = :id ORDER BY role_id")
                .param("id", accountId)
                .query(Long.class)
                .list();
    }

    static final class BadDecisions extends RuntimeException {
        BadDecisions(String message) {
            super(message);
        }
    }

    /** 每行 {@code 邮箱 link <用户名>}、{@code 邮箱 skip} 或 {@code 邮箱 rename <用户名>}；空行与 {@code #} 开头的行忽略。 */
    static List<Decision> readDecisions(Path file) {
        if (file == null) {
            return List.of();
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BadDecisions("cannot read " + file);
        }
        List<Decision> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\s+");
            String action = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "";
            boolean ok = switch (action) {
                case "skip" -> parts.length == 2;
                case "link", "rename" -> parts.length == 3;
                default -> false;
            };
            if (!ok) {
                throw new BadDecisions("line " + (i + 1) + ": expected '<email> link <username>', '<email> skip'"
                        + " or '<email> rename <username>'");
            }
            if (!seen.add(parts[0].toLowerCase(Locale.ROOT))) {
                throw new BadDecisions("line " + (i + 1) + ": duplicate email");
            }
            out.add(new Decision(parts[0], action, parts.length == 3 ? parts[2] : null));
        }
        return out;
    }
}
