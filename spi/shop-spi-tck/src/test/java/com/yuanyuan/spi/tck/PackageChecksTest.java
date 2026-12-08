package com.yuanyuan.spi.tck;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.plugin.tckbad.BadProviders;
import com.yuanyuan.plugin.tckgood.GoodPlugin;
import com.yuanyuan.plugin.tckgood.GoodProvider;
import com.yuanyuan.plugin.tckgood.ProbeProvider;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.tckfixture.FixtureSpecs;
import fixture.tck.Misplaced;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 每项检查对合规夹具通过、对故意违规的夹具失败（平台 SPI 计划 R5 验收）。 */
class PackageChecksTest {

    private static final List<ContractSpec<?>> SPECS = List.of(FixtureSpecs.FIXTURE);

    private static PackageUnderTest pkg(
            String type,
            List<String> requires,
            JavaClasses classes,
            List<CapabilityProvider> providers,
            List<BusinessPlugin> plugins) {
        return new PackageUnderTest(
                "tck-good", "1.0.0", type, false, requires, null, classes, providers, plugins, List.of());
    }

    private static PackageUnderTest good(CapabilityProvider... providers) {
        return pkg(
                "connector",
                List.of("shop-spi-fixture:[1.0,2.0)"),
                new ClassFileImporter().importClasses(GoodProvider.class, GoodPlugin.class, ProbeProvider.class),
                List.of(providers),
                List.of(new GoodPlugin()));
    }

    @Test
    void aConformingPackagePassesEveryCheck() {
        PackageUnderTest pkg = good(new GoodProvider(), new ProbeProvider());

        assertThat(PackageChecks.manifest(pkg)).isEmpty();
        assertThat(PackageChecks.services(pkg)).isEmpty();
        assertThat(PackageChecks.businessPlugin(pkg)).isEmpty();
        assertThat(PackageChecks.namespace(pkg)).isEmpty();
        assertThat(PackageChecks.dependencies(pkg)).isEmpty();
        assertThat(PackageChecks.descriptors(pkg)).isEmpty();
        assertThat(PackageChecks.contractVersions(pkg)).isEmpty();
        assertThat(PackageChecks.capabilities(pkg, SPECS)).isEmpty();
    }

    @Test
    void aPackageWithoutContractsNeedsNoSpiRequires() {
        PackageUnderTest pkg = pkg(
                "connector",
                List.of(),
                new ClassFileImporter().importClasses(ProbeProvider.class, GoodPlugin.class),
                List.of(new ProbeProvider()),
                List.of(new GoodPlugin()));

        assertThat(PackageChecks.manifest(pkg)).isEmpty();
        assertThat(PackageChecks.contractVersions(pkg)).isEmpty();
        assertThat(PackageChecks.capabilities(pkg, List.of())).isEmpty();
    }

    @Test
    void manifestNeedsAKnownTypeAndWellFormedRanges() {
        PackageUnderTest pkg = new PackageUnderTest(
                "Bad_Code",
                null,
                "plugin",
                false,
                List.of("shop-spi-fixture:[2.0,1.0)", "payment:[1.0,2.0)", "shop-spi-fixture:latest"),
                null,
                new ClassFileImporter().importClasses(GoodPlugin.class),
                List.of(),
                List.of(),
                List.of());

        assertThat(PackageChecks.manifest(pkg))
                .hasSize(6)
                .anyMatch(v -> v.contains("installId"))
                .anyMatch(v -> v.contains("no version"))
                .anyMatch(v -> v.contains("plugin.type"))
                .anyMatch(v -> v.contains("[2.0,1.0)"))
                .anyMatch(v -> v.contains("payment:[1.0,2.0)"))
                .anyMatch(v -> v.contains("latest"));
    }

    @Test
    void exactlyOneBusinessPluginNamedAfterTheCode() {
        BusinessPlugin wrongName = new GoodPlugin();
        wrongName.setName("other");

        assertThat(PackageChecks.businessPlugin(good().withPlugins(List.of())))
                .singleElement()
                .asString()
                .contains("exactly one BusinessPlugin");
        assertThat(PackageChecks.businessPlugin(good().withPlugins(List.of(wrongName))))
                .singleElement()
                .asString()
                .contains("must equal the package code tck-good");
    }

    @Test
    void classesOutsideThePackageNamespaceOrUnderTwoRootsFail() {
        PackageUnderTest misplaced =
                good().withClasses(new ClassFileImporter().importClasses(GoodProvider.class, Misplaced.class));
        PackageUnderTest twoRoots =
                good().withClasses(new ClassFileImporter().importClasses(GoodProvider.class, BadProviders.class));

        assertThat(PackageChecks.namespace(misplaced))
                .singleElement()
                .asString()
                .contains("fixture.tck.Misplaced");
        assertThat(PackageChecks.namespace(twoRoots))
                .singleElement()
                .asString()
                .contains("com.yuanyuan.plugin.tckbad.", "com.yuanyuan.plugin.tckgood.");
    }

    @Test
    void usingNonSharedPlatformClassesOrAnotherPackageFails() {
        PackageUnderTest pkg =
                good().withClasses(new ClassFileImporter().importClasses(BadProviders.UsesPlatform.class));

        assertThat(PackageChecks.dependencies(pkg))
                .anyMatch(v -> v.contains("depends on com.yuanyuan.common.BizException"))
                .anyMatch(v -> v.contains("depends on com.yuanyuan.common.CommonError"))
                .anyMatch(v -> v.contains("depends on com.yuanyuan.spi.tck.VersionRanges"))
                .noneMatch(v -> v.contains("depends on com.yuanyuan.spi.tckfixture"));
        assertThat(PackageChecks.allowedTarget("com.yuanyuan.plugin.other.Foo", "com.yuanyuan.plugin.mine."))
                .isFalse();
        assertThat(PackageChecks.allowedTarget("com.yuanyuan.spi.runtime.SpiInvoker", "com.yuanyuan.plugin.mine."))
                .isFalse();
        assertThat(PackageChecks.allowedTarget("com.yuanyuan.common.Money$1", null))
                .isTrue();
        assertThat(PackageChecks.allowedTarget("com.yuanyuan.common.model.FulfillmentType", null))
                .isTrue();
        assertThat(PackageChecks.allowedTarget("com.yuanyuan.bmf.plugin.BusinessPlugin", null))
                .isTrue();
        assertThat(PackageChecks.allowedTarget("com.stripe.Stripe", null)).isTrue();
    }

    @Test
    void supportLibraryIsAllowedOnlyWhenBundledInLib(@TempDir Path dir) throws Exception {
        String kit = "com.yuanyuan.pluginkit.PluginSettings";
        // 没有产物目录、没有 lib/、lib/ 里没带公共库：都不放行（写成 provided 或漏列 privateArtifacts）
        assertThat(PackageChecks.bundledLibraries(null)).isEmpty();
        assertThat(PackageChecks.bundledLibraries(dir)).isEmpty();
        Files.createDirectories(dir.resolve("lib"));
        Files.writeString(dir.resolve("lib/jackson-core-3.0.0.jar"), "");
        assertThat(PackageChecks.bundledLibraries(dir)).isEmpty();
        assertThat(PackageChecks.allowedTarget(kit, "com.yuanyuan.plugin.mine.", PackageChecks.bundledLibraries(dir)))
                .isFalse();

        Files.writeString(dir.resolve("lib/shop-plugin-kit-0.1.0-SNAPSHOT.jar"), "");
        assertThat(PackageChecks.bundledLibraries(dir)).containsExactly("com.yuanyuan.pluginkit.");
        assertThat(PackageChecks.allowedTarget(kit, "com.yuanyuan.plugin.mine.", PackageChecks.bundledLibraries(dir)))
                .isTrue();
        // 带着公共库也不放行平台其他类
        assertThat(PackageChecks.allowedTarget(
                        "com.yuanyuan.common.BizException",
                        "com.yuanyuan.plugin.mine.",
                        Set.of("com.yuanyuan.pluginkit.")))
                .isFalse();
    }

    @Test
    void descriptorsMustBeStableReadableAndUniquePerContract() {
        PackageUnderTest pkg = good(
                new BadProviders.MissingPort(),
                new BadProviders.DuplicateCode(),
                new BadProviders.Unstable(),
                new BadProviders.Throwing());

        assertThat(PackageChecks.descriptors(pkg))
                .hasSize(3)
                .anyMatch(v -> v.contains("provider code missing-port of FixtureProvider is used by both"))
                .anyMatch(v -> v.contains("Unstable descriptor() must return the same value"))
                .anyMatch(v -> v.contains("Throwing descriptor() failed"));
    }

    @Test
    void implementedContractsMustBeDeclaredInRange() {
        PackageUnderTest undeclared = good(new GoodProvider()).withRequires(List.of());
        PackageUnderTest outOfRange = good(new GoodProvider()).withRequires(List.of("shop-spi-fixture:[1.3,2.0)"));
        PackageUnderTest newer = good(new BadProviders.NewerContractVersion());
        PackageUnderTest otherMajor =
                good(new BadProviders.OtherMajor()).withRequires(List.of("shop-spi-fixture:[1.0,)"));

        assertThat(PackageChecks.contractVersions(undeclared))
                .singleElement()
                .asString()
                .contains("has no shop-spi-fixture:<range>");
        assertThat(PackageChecks.contractVersions(outOfRange))
                .anyMatch(v -> v.contains("FixtureProvider 1.2 which is outside shop-spi-fixture:[1.3,2.0)"))
                .anyMatch(v -> v.contains("descriptor contractVersion 1.1 is outside"));
        assertThat(PackageChecks.contractVersions(newer))
                .singleElement()
                .asString()
                .contains("1.3 is newer than the contract it was built against");
        assertThat(PackageChecks.contractVersions(otherMajor))
                .singleElement()
                .asString()
                .contains("different major version");
    }

    @Test
    void declaredCapabilitiesMustMatchPorts() {
        assertThat(PackageChecks.capabilities(good(new BadProviders.MissingPort()), SPECS))
                .singleElement()
                .asString()
                .contains("declares [PLACE_ORDER] but does not provide port orders()");
        assertThat(PackageChecks.capabilities(good(new BadProviders.UndeclaredPort()), SPECS))
                .singleElement()
                .asString()
                .contains("provides port orders() but declares none of [CHANGE_ADDRESS, PLACE_ORDER]");
        assertThat(PackageChecks.capabilities(good(new BadProviders.UnknownCapability()), SPECS))
                .singleElement()
                .asString()
                .contains("TELEPORT", "not in the TCK spec of [FixtureProvider]");
        assertThat(PackageChecks.capabilities(good(new GoodProvider()), List.of()))
                .hasSize(2)
                .allMatch(v -> v.contains("not in the TCK spec"));
    }

    @Test
    void contractSpecRejectsAmbiguousMappings() {
        var builder = ContractSpec.of(com.yuanyuan.spi.tckfixture.FixtureProvider.class)
                .port("catalog", p -> p.catalog(), "CATALOG_SYNC");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> builder.port("orders", p -> p.orders(), "CATALOG_SYNC"))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> builder.port("orders", p -> p.orders()))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> builder.capability("CATALOG_SYNC"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
