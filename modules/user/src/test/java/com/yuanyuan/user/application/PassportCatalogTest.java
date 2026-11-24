package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.domain.PresetRoles;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Passport 目录登记请求体（变更 5-#785）：Passport 对整份请求做校验，任何一个码不合规整份被拒（400 reserved_code / invalid_code）。 */
class PassportCatalogTest {

    @Test
    void passportModeOmitsCodesManagedByPassport() {
        PassportCatalog.Body body = PassportCatalog.body(StaffMode.PASSPORT, "v1");
        Set<String> codes = codes(body);
        assertThat(codes).doesNotContain(Permissions.SYSTEM_ACCOUNT, Permissions.SYSTEM_ROLE, "*");
        assertThat(codes).hasSize(Permissions.ALL.size() - 2);
        assertThat(body.version()).isEqualTo("v1");
    }

    @Test
    void localModeSendsTheFullCatalog() {
        assertThat(codes(PassportCatalog.body(StaffMode.LOCAL, "v1")))
                .containsExactlyInAnyOrderElementsOf(Permissions.ALL.stream()
                        .map(Permissions.Definition::code)
                        .toList());
    }

    @Test
    void presetsExcludeAdminAndOnlyUseDeclaredNonReservedCodes() {
        for (StaffMode mode : StaffMode.values()) {
            PassportCatalog.Body body = PassportCatalog.body(mode, "v1");
            Set<String> declared = codes(body);
            assertThat(body.presetRoles())
                    .extracting(PassportCatalog.PresetEntry::key)
                    .containsExactlyInAnyOrder(
                            "self_ops",
                            "warehouse",
                            "cs",
                            "finance",
                            "compliance",
                            "cs_lead",
                            "ops",
                            "legal",
                            "technician",
                            "risk",
                            "b2b_sales",
                            "b2b_lead");
            for (PassportCatalog.PresetEntry p : body.presetRoles()) {
                assertThat(p.permissions()).as(p.key()).isNotEmpty().allSatisfy(code -> {
                    assertThat(declared).contains(code);
                    assertThat(code).doesNotStartWith("passport:").isNotEqualTo("*");
                });
            }
            assertThat(declared).noneMatch(c -> c.startsWith("passport:"));
        }
    }

    @Test
    void versionIsDeterministicAndChangesWithContentOrMode() {
        String a = PassportCatalog.version(StaffMode.PASSPORT, "", "");
        assertThat(a).matches("[0-9a-f]{12}");
        assertThat(PassportCatalog.version(StaffMode.PASSPORT, null, null)).isEqualTo(a);
        // 同一构建先在 LOCAL + catalog-sync 登记，再切 PASSPORT：内容不同，版本必须不同，否则 Passport 视为无变化
        assertThat(PassportCatalog.version(StaffMode.LOCAL, "", "")).isNotEqualTo(a);
        assertThat(PassportCatalog.version(StaffMode.PASSPORT, "1.4.0", "abc1234"))
                .isEqualTo("1.4.0+abc1234." + a);
        assertThat(PassportCatalog.version(StaffMode.PASSPORT, "1.4.0", "")).isEqualTo("1.4.0." + a);
    }

    @Test
    void presetsAreSortedSoThePayloadIsStable() {
        for (PassportCatalog.PresetEntry p :
                PassportCatalog.body(StaffMode.PASSPORT, "v").presetRoles()) {
            assertThat(p.permissions()).isSorted();
        }
        assertThat(PresetRoles.ALL).hasSize(13);
    }

    private static Set<String> codes(PassportCatalog.Body body) {
        return body.permissions().stream()
                .map(PassportCatalog.PermissionEntry::code)
                .collect(Collectors.toSet());
    }
}
