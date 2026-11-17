package com.yuanyuan.spi.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.plugin.tckbad.BadProviders;
import com.yuanyuan.plugin.tckgood.GoodPlugin;
import com.yuanyuan.plugin.tckgood.GoodProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 从构建产物读清单、按本模块的服务登记实例化。 */
class PackageUnderTestTest {

    @TempDir
    Path dir;

    @Test
    void readsTheManifestAndInstantiatesOnlyRegisteredServices() throws IOException {
        Path pkgDir = Files.createDirectories(dir.resolve("plugin/tck-good-1.0.0"));
        Files.writeString(pkgDir.resolve("plugin-manifest.json"), """
                {"installId":"tck-good","version":"1.0.0","pluginJar":"plugin.jar","libs":[]}
                """);
        Files.writeString(pkgDir.resolve("plugin.properties"), """
                plugin.type=connector
                plugin.spiRequires=shop-spi-fixture:[1.0,2.0);shop-spi-other:[3.1,4.0)
                plugin.critical=true
                """);
        Files.writeString(pkgDir.resolve("plugin.jar"), "");
        Path classes = Files.createDirectories(dir.resolve("classes/META-INF/services"))
                .getParent()
                .getParent();
        Files.writeString(classes.resolve(PackageUnderTest.PROVIDER_SERVICE), """
                # 提供方
                %s
                %s  # 没有无参构造
                com.yuanyuan.plugin.tckgood.Missing
                %s
                """.formatted(
                        GoodProvider.class.getName(),
                        BadProviders.NoDefaultConstructor.class.getName(),
                        GoodPlugin.class.getName()));
        Files.writeString(classes.resolve(PackageUnderTest.PLUGIN_SERVICE), GoodPlugin.class.getName() + "\n");

        PackageUnderTest pkg = PackageUnderTest.load(pkgDir, classes, getClass().getClassLoader());

        assertThat(pkg.code()).isEqualTo("tck-good");
        assertThat(pkg.version()).isEqualTo("1.0.0");
        assertThat(pkg.type()).isEqualTo("connector");
        assertThat(pkg.critical()).isTrue();
        assertThat(pkg.spiRequires()).containsExactly("shop-spi-fixture:[1.0,2.0)", "shop-spi-other:[3.1,4.0)");
        assertThat(pkg.providers()).singleElement().isInstanceOf(GoodProvider.class);
        assertThat(pkg.businessPlugins()).singleElement().isInstanceOf(GoodPlugin.class);
        assertThat(pkg.loadErrors())
                .hasSize(3)
                .anyMatch(e -> e.contains("NoDefaultConstructor has no public no-arg constructor"))
                .anyMatch(e -> e.contains("Missing is registered as CapabilityProvider but the class does not exist"))
                .anyMatch(e -> e.contains("GoodPlugin is registered as CapabilityProvider but does not implement it"));
        assertThat(PackageChecks.manifest(pkg)).isEmpty();
        assertThat(PackageChecks.services(pkg)).hasSize(3);
    }

    @Test
    void aMissingManifestFailsTheManifestCheck() throws IOException {
        Path pkgDir = Files.createDirectories(dir.resolve("empty"));
        Path classes = Files.createDirectories(dir.resolve("classes"));

        PackageUnderTest pkg = PackageUnderTest.load(pkgDir, classes, getClass().getClassLoader());

        assertThat(PackageChecks.manifest(pkg))
                .anyMatch(v -> v.contains("installId"))
                .anyMatch(v -> v.contains("plugin.type"))
                .anyMatch(v -> v.contains("no plugin.jar"));
        assertThat(PackageChecks.businessPlugin(pkg)).singleElement().asString().contains("found 0");
    }

    @Test
    void theTckRunsOnlyAfterThePackagePhase() {
        assertThatThrownBy(() -> PackageUnderTest.load(
                        dir.resolve("nope"), dir, getClass().getClassLoader()))
                .hasMessageContaining("after the package phase");
        assertThatThrownBy(PackageUnderTest::fromSystemProperties).hasMessageContaining("plugin-tck execution");
    }
}
