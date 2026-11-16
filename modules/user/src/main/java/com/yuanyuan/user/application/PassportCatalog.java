package com.yuanyuan.user.application;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.domain.PresetRoles;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Passport 权限目录登记的请求体（变更 5-#785，Passport 计划 Task 6）。
 *
 * <ul>
 *   <li>permissions 取 {@link Permissions#ALL}；PASSPORT 模式下去掉 {@code system:account}、{@code system:role}
 *       （员工账号与角色改在 Passport 管理，Passport 把未声明的码标为废弃）；
 *   <li>presetRoles 取 {@link PresetRoles}，不发 {@code admin}（Passport 内置，持有 {@code *}）；
 *   <li>顺序固定（权限按目录顺序、预设按 id、预设内的码排序），同一份内容每次算出同一个版本。
 * </ul>
 */
final class PassportCatalog {

    /** PASSPORT 模式下不登记的码：由 Passport 自己的成员与角色管理取代。 */
    static final Set<String> MANAGED_BY_PASSPORT = Set.of(Permissions.SYSTEM_ACCOUNT, Permissions.SYSTEM_ROLE);

    record PermissionEntry(String code, String name, boolean sensitive) {}

    record PresetEntry(String key, String name, List<String> permissions) {}

    record Body(String version, List<PermissionEntry> permissions, List<PresetEntry> presetRoles) {}

    private PassportCatalog() {}

    static Body body(StaffMode mode, String version) {
        return new Body(version, permissions(mode), presetRoles());
    }

    static List<PermissionEntry> permissions(StaffMode mode) {
        return Permissions.ALL.stream()
                .filter(d -> mode != StaffMode.PASSPORT || !MANAGED_BY_PASSPORT.contains(d.code()))
                .map(d -> new PermissionEntry(d.code(), d.name(), d.sensitive()))
                .toList();
    }

    static List<PresetEntry> presetRoles() {
        return PresetRoles.ALL.stream()
                .filter(r -> !PresetRoles.ADMIN_KEY.equals(r.key()))
                .sorted(Comparator.comparingLong(PresetRoles.PresetRole::localId))
                .map(r -> new PresetEntry(
                        r.key(), r.name(), r.permissions().stream().sorted().toList()))
                .toList();
    }

    /**
     * 目录版本：内容（发送的权限与预设）的 SHA-256 前 12 位；配了构建版本时前缀 {@code <版本>+<提交号>.}。
     * 内容摘要总是带上：同一构建先在 LOCAL + catalog-sync 登记、再切 PASSPORT 时发送的码不同，版本也必须不同，
     * 否则 Passport 视为已登记而不做任何改动。
     */
    static String version(StaffMode mode, String buildVersion, String commit) {
        StringBuilder canonical = new StringBuilder();
        for (PermissionEntry p : permissions(mode)) {
            canonical
                    .append("P|")
                    .append(p.code())
                    .append('|')
                    .append(p.name())
                    .append('|')
                    .append(p.sensitive())
                    .append('\n');
        }
        for (PresetEntry r : presetRoles()) {
            canonical
                    .append("R|")
                    .append(r.key())
                    .append('|')
                    .append(r.name())
                    .append('|')
                    .append(String.join(",", r.permissions()))
                    .append('\n');
        }
        String digest = Hashes.sha256Hex(canonical.toString()).substring(0, 12);
        if (buildVersion == null || buildVersion.isBlank()) {
            return digest;
        }
        String prefix = buildVersion.trim() + (commit == null || commit.isBlank() ? "" : "+" + commit.trim());
        // Passport 限制 version 不超过 128 字符
        return (prefix.length() > 100 ? prefix.substring(0, 100) : prefix) + "." + digest;
    }
}
