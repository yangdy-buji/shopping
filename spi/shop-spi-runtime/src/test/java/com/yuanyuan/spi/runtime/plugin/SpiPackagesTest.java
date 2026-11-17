package com.yuanyuan.spi.runtime.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.runtime.SpiRuntimeProperties;
import com.yuanyuan.spi.runtime.fixture.PingProvider;
import com.yuanyuan.spi.runtime.fixture.TestPackages;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpiPackagesTest {

    @TempDir
    Path tmp;

    private Path plugins() throws Exception {
        return Files.createDirectories(tmp.resolve("plugins"));
    }

    private SpiPackages packages() {
        return new SpiPackages(tmp.resolve("work"), SpiRuntimeProperties.SHARED_PACKAGES, Clock.systemUTC());
    }

    private void ok(Path plugins, String code, String providerCode) {
        TestPackages.in(plugins)
                .code(code)
                .plainBusinessPlugin("p." + code.replace('-', '_'))
                .pingProvider("p." + code.replace('-', '_'), providerCode, "", "return \"charged\";")
                .property("plugin.type=connector")
                .property("plugin.spiRequires=shop-spi-ping:[1.0,2.0)")
                .build(code + "-1.0.0");
    }

    @Test
    void loadsEveryPackageAndFindsItsProviders() throws Exception {
        Path plugins = plugins();
        ok(plugins, "pkg-a", "a");
        ok(plugins, "pkg-b", "b");

        SpiPackages packages = packages().load(plugins);

        assertThat(packages.statuses())
                .extracting(PackageStatus::code, PackageStatus::state, PackageStatus::type)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("pkg-a", PackageStatus.State.ACTIVE, "connector"),
                        org.assertj.core.groups.Tuple.tuple("pkg-b", PackageStatus.State.ACTIVE, "connector"));
        assertThat(packages.catalog().of(PingProvider.class)).containsOnlyKeys("a", "b");
        ProviderEntry a = packages.catalog().find(PingProvider.class, "a").orElseThrow();
        assertThat(a.packageCode()).isEqualTo("pkg-a");
        assertThat(a.packageVersion()).isEqualTo("1.0.0");
        // 实现由包自己的加载器加载，契约是平台的同一个 Class
        assertThat(a.instance().getClass().getClassLoader()).isSameAs(a.classLoader());
        assertThat(a.instance()).isInstanceOf(PingProvider.class);
        // 包目录只读也可以：插件管理复制到工作目录
        assertThat(tmp.resolve("work/pkg-a/1.0.0/plugin.jar")).exists();
    }

    @Test
    void aFailingNonCriticalPackageIsMarkedFailedAndOthersStillLoad() throws Exception {
        Path plugins = plugins();
        ok(plugins, "pkg-a", "a");
        TestPackages.in(plugins)
                .code("pkg-init")
                .source("p.init.Plugin", """
                        package p.init;
                        public class Plugin extends com.yuanyuan.bmf.plugin.BusinessPlugin {
                          public Plugin() { setName("pkg-init"); }
                          @Override protected void doInitialization(com.yuanyuan.bmf.plugin.EnvEnum env,
                              org.springframework.util.MultiValueMap<String, String> p) { throw new IllegalStateException("cannot init"); }
                        }
                        """)
                .service("com.yuanyuan.bmf.plugin.BusinessPlugin", "p.init.Plugin")
                .build("pkg-init");
        // 提供方的静态初始化抛 Error：插件管理只捕获 RuntimeException，这里也只能标这个包失败
        TestPackages.in(plugins)
                .code("pkg-error")
                .plainBusinessPlugin("p.err")
                .pingProvider(
                        "p.err",
                        "err",
                        "if (Boolean.TRUE) throw new ExceptionInInitializerError(\"boom\");",
                        "return null;")
                .build("pkg-error");

        SpiPackages packages = packages().load(plugins);

        assertThat(packages.status("pkg-a").orElseThrow().state()).isEqualTo(PackageStatus.State.ACTIVE);
        assertThat(packages.status("pkg-init").orElseThrow().state()).isEqualTo(PackageStatus.State.FAILED);
        assertThat(packages.status("pkg-init").orElseThrow().error()).contains("cannot init");
        assertThat(packages.status("pkg-error").orElseThrow().state()).isEqualTo(PackageStatus.State.FAILED);
        assertThat(packages.status("pkg-error").orElseThrow().error()).contains("boom");
        assertThat(packages.catalog().of(PingProvider.class)).containsOnlyKeys("a");
    }

    @Test
    void aFailingCriticalPackageFailsTheWholeLoad() throws Exception {
        Path plugins = plugins();
        ok(plugins, "pkg-a", "a");
        TestPackages.in(plugins)
                .code("pkg-pay")
                .pingProvider("p.pay", "pay", "", "return null;")
                .property("plugin.critical=true")
                .build("pkg-pay"); // 没有 BusinessPlugin：插件管理拒绝加载

        assertThatThrownBy(() -> packages().load(plugins))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("critical SPI package failed")
                .hasMessageContaining("pkg-pay");
    }

    @Test
    void rejectsContractVersionsOutsideTheDeclaredRangeAndDuplicateProviderCodes() throws Exception {
        Path plugins = plugins();
        ok(plugins, "pkg-a", "a");
        TestPackages.in(plugins)
                .code("pkg-old")
                .plainBusinessPlugin("p.old")
                .pingProvider("p.old", "old", "", "return null;")
                .property("plugin.spiRequires=shop-spi-ping:[2.0,3.0)")
                .build("pkg-old");
        TestPackages.in(plugins)
                .code("pkg-dup")
                .plainBusinessPlugin("p.dup")
                .pingProvider("p.dup", "a", "", "return null;")
                .build("pkg-dup");
        TestPackages.in(plugins).code("pkg-a").plainBusinessPlugin("p.again").build("pkg-a-copy");

        SpiPackages packages = packages().load(plugins);

        assertThat(packages.status("pkg-old").orElseThrow().error()).contains("PingProvider 1.2 is outside");
        assertThat(packages.status("pkg-dup").orElseThrow().error()).contains("already provided by package pkg-a");
        assertThat(packages.statuses()).anySatisfy(s -> {
            assertThat(s.source()).isEqualTo("pkg-a-copy");
            assertThat(s.error()).contains("duplicate package code pkg-a");
        });
        assertThat(packages.status("pkg-a").orElseThrow().state()).isEqualTo(PackageStatus.State.ACTIVE);
        assertThat(packages.catalog()
                        .find(PingProvider.class, "a")
                        .orElseThrow()
                        .packageCode())
                .isEqualTo("pkg-a");
    }

    @Test
    void disablingAPackageRemovesItsProviders() throws Exception {
        Path plugins = plugins();
        ok(plugins, "pkg-a", "a");
        ok(plugins, "pkg-b", "b");
        SpiPackages packages = packages().load(plugins);

        assertThat(packages.disable("pkg-a")).isTrue();

        assertThat(packages.catalog().of(PingProvider.class)).containsOnlyKeys("b");
        assertThat(packages.status("pkg-a").orElseThrow().state()).isEqualTo(PackageStatus.State.DISABLED);
    }

    @Test
    void missingDirectoryMeansNoPackages() {
        SpiPackages packages = packages().load(tmp.resolve("absent"));
        assertThat(packages.statuses()).isEmpty();
        assertThat(packages.catalog().all()).isEmpty();
    }

    @Test
    void contractVersionRanges() {
        assertThat(ContractVersions.inRange("1.2", "[1.0,2.0)")).isTrue();
        assertThat(ContractVersions.inRange("2.0", "[1.0,2.0)")).isFalse();
        assertThat(ContractVersions.inRange("2.0", "[1.0,2.0]")).isTrue();
        assertThat(ContractVersions.inRange("1.0", "(1.0,2.0)")).isFalse();
        assertThat(ContractVersions.inRange("3.1", "[1.0,)")).isTrue();
        assertThat(ContractVersions.inRange("1.1", "1.0")).isTrue();
        assertThat(ContractVersions.inRange("0.9", "1.0")).isFalse();
        assertThat(ContractVersions.inRange("1.0", "[1.0]")).isTrue();
    }
}
