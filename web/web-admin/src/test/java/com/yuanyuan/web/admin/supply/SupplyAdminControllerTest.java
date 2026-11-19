package com.yuanyuan.web.admin.supply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceVariantView;
import com.yuanyuan.user.api.Permissions;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * 供应链后台接口的权限划分（平台 SPI 计划 S8，platform-spi #390）：读接口对 supply:read 开放；写接口一律要 supply:manage 或 supply:operate，
 * 只有 supply:read 的账号调用会被 AccessInterceptor 拒绝（403，HTTP 层见 app 的 SupplyAdminHttpIntegrationTest）。另测发品草稿拼装、
 * 包匹配与工单动作解析。
 */
class SupplyAdminControllerTest {

    static final List<Class<?>> CONTROLLERS = List.of(
            SupplierAdminController.class,
            SourceCatalogAdminController.class,
            BindingAdminController.class,
            PurchaseOrderAdminController.class,
            SupplyExceptionAdminController.class,
            CarrierMappingAdminController.class,
            SupplyHealthAdminController.class,
            DeliveryIssueAdminController.class);

    private static List<Method> endpoints(Class<?> type) {
        List<Method> out = new ArrayList<>();
        for (Method m : type.getDeclaredMethods()) {
            if (m.isAnnotationPresent(GetMapping.class)
                    || m.isAnnotationPresent(PostMapping.class)
                    || m.isAnnotationPresent(PutMapping.class)) {
                out.add(m);
            }
        }
        return out;
    }

    @Test
    void writeEndpointsNeverAcceptReadOnlyPermission() {
        int writes = 0;
        for (Class<?> c : CONTROLLERS) {
            for (Method m : endpoints(c)) {
                if (m.isAnnotationPresent(GetMapping.class)) {
                    continue;
                }
                writes++;
                List<String> perms =
                        Arrays.asList(m.getAnnotation(RequirePermission.class).value());
                assertThat(perms).as(c.getSimpleName() + "#" + m.getName()).doesNotContain(Permissions.SUPPLY_READ);
                assertThat(perms)
                        .as(c.getSimpleName() + "#" + m.getName())
                        .isNotEmpty()
                        .allMatch(p -> p.equals(Permissions.SUPPLY_MANAGE) || p.equals(Permissions.SUPPLY_OPERATE));
            }
        }
        assertThat(writes).isGreaterThanOrEqualTo(15);
    }

    @Test
    void readOnlyStaffCanReadEveryListAndDetail() {
        for (Class<?> c : CONTROLLERS) {
            for (Method m : endpoints(c)) {
                if (!m.isAnnotationPresent(GetMapping.class)) {
                    continue;
                }
                RequirePermission rp = m.getAnnotation(RequirePermission.class);
                assertThat(rp).as(c.getSimpleName() + "#" + m.getName()).isNotNull();
                boolean costsOrManages = m.getName().equals("search")
                        || m.getName().equals("availableConnections")
                        || m.getName().startsWith("listing");
                if (!costsOrManages) {
                    assertThat(rp.value())
                            .as(c.getSimpleName() + "#" + m.getName())
                            .contains(Permissions.SUPPLY_READ);
                }
            }
        }
    }

    @Test
    void operatingPurchaseOrdersAndTicketsNeedsOperateAndMaintenanceNeedsManage() throws Exception {
        assertThat(SupplyExceptionAdminController.class
                        .getDeclaredMethod(
                                "resolve",
                                String.class,
                                SupplyExceptionAdminController.SupExceptionResolveRequest.class,
                                String.class,
                                jakarta.servlet.http.HttpServletRequest.class)
                        .getAnnotation(RequirePermission.class)
                        .value())
                .containsExactly(Permissions.SUPPLY_OPERATE);
        assertThat(BindingAdminController.class
                        .getDeclaredMethod(
                                "bind",
                                BindingAdminController.SupBindingRequest.class,
                                String.class,
                                jakarta.servlet.http.HttpServletRequest.class)
                        .getAnnotation(RequirePermission.class)
                        .value())
                .containsExactly(Permissions.SUPPLY_MANAGE);
    }

    @Test
    void listingDraftFillsReferenceRevisionVariantsAndTitleFromTheSource() {
        String template = """
                ---
                specVersion: listing-md/v1
                externalRef: <your-family-id>
                revision: 1
                categoryId: "77"
                brand: <brand>
                variants:
                  - sellerSku: <sku>
                    gtin: "<12-14 digits from the barcode>"   # leave out only when it can't be verified
                    weightLb: <lb>   # packaged weight
                    packageDimsIn: [<l>, <w>, <h>]   # package size
                images:
                ---
                ## Title
                <Brand Model Product Type, Key Attribute, Key Attribute>

                ## Sources
                - <URL or uploadId> (<which fields it supports>)
                """;
        SourceProductView src = new SourceProductView(
                9L,
                3L,
                "EXT-9",
                "Ceramic Mug 12oz",
                "C1",
                "ACTIVE",
                "APPROVED",
                null,
                Instant.EPOCH,
                List.of(
                        new SourceVariantView(
                                1L,
                                "V-1",
                                "MUG-RED",
                                Map.of(),
                                454,
                                "254x127x101.6",
                                null,
                                Money.usd(BigDecimal.ONE),
                                "ACTIVE"),
                        new SourceVariantView(
                                2L, "V 2", "bad sku!", Map.of(), null, null, null, Money.usd(BigDecimal.ONE), "ACTIVE"),
                        new SourceVariantView(
                                3L, "V-3", "OLD", Map.of(), null, null, null, Money.usd(BigDecimal.ONE), "DELISTED")));
        String md = SourceCatalogAdminController.draft(template, src, "SRC-9", 2);
        assertThat(md)
                .contains("externalRef: SRC-9\n")
                .contains("revision: 2\n")
                .contains("  - sellerSku: MUG-RED\n    weightLb: 1.00\n    packageDimsIn: [10.0, 5.0, 4.0]\n")
                .contains("  - sellerSku: SRC-V-2\n    weightLb: <lb>")
                .doesNotContain("gtin")
                .doesNotContain("OLD")
                .contains("## Title\nCeramic Mug 12oz\n")
                .contains("- supplier source EXT-9");
    }

    @Test
    void healthStatsAreTakenFromThePackageThatProvidesTheSupplier() {
        List<PackageStatus> packages = List.of(
                new PackageStatus(
                        "payment-stripe",
                        "1",
                        "a",
                        "CAPABILITY",
                        true,
                        PackageStatus.State.ACTIVE,
                        List.of("StripePaymentProvider:manual"),
                        null,
                        Instant.EPOCH),
                new PackageStatus(
                        "supply-manual",
                        "1",
                        "b",
                        "CAPABILITY",
                        false,
                        PackageStatus.State.ACTIVE,
                        List.of("ManualSupplierProvider:manual"),
                        null,
                        Instant.EPOCH));
        assertThat(SupplyHealthAdminController.packageOf("manual", packages)).contains("supply-manual");
        assertThat(SupplyHealthAdminController.packageOf("cj", packages)).isEmpty();
    }

    @Test
    void unknownTicketActionIsRejected() {
        assertThat(SupplyExceptionAdminController.action(
                        new SupplyExceptionAdminController.SupExceptionResolveRequest(0, "SWITCH_SOURCE", null, null)))
                .isEqualTo(com.yuanyuan.supply.api.SupplyExceptionApi.Action.SWITCH_SOURCE);
        assertThatThrownBy(() -> SupplyExceptionAdminController.action(
                        new SupplyExceptionAdminController.SupExceptionResolveRequest(0, "DELETE", null, null)))
                .isInstanceOf(BizException.class);
    }
}
