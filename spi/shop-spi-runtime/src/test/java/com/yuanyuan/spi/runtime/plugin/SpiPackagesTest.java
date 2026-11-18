package com.yuanyuan.spi.runtime.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.SpiRuntimeProperties;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.ScenePackages;
import com.yuanyuan.spi.runtime.ext.SceneSettings;
import com.yuanyuan.spi.runtime.fixture.PickOneExt;
import com.yuanyuan.spi.runtime.fixture.PingProvider;
import com.yuanyuan.spi.runtime.fixture.TestPackages;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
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

    /** 场景包（R4）：ScenePlugin + 一个 PickOneExt 实现，按 TestPackages 现场编译打包。 */
    private void scene(Path plugins, String code, String type, boolean withScenePlugin) {
        String pkg = "s." + code.replace('-', '_');
        TestPackages t = TestPackages.in(plugins)
                .code(code)
                .source(pkg + ".Pick", """
                        package %s;
                        @com.yuanyuan.spi.ext.Extension(point = com.yuanyuan.spi.runtime.fixture.PickOneExt.class, match = "*")
                        public class Pick extends com.yuanyuan.spi.scene.SceneExtension
                            implements com.yuanyuan.spi.runtime.fixture.PickOneExt {
                          public String pick() {
                            boolean own = Thread.currentThread().getContextClassLoader() == getClass().getClassLoader();
                            return "%s" + (own ? "" : "!tccl");
                          }
                        }
                        """.formatted(pkg, code))
                .property("plugin.type=" + type);
        if (withScenePlugin) {
            t.source(pkg + ".Scene", """
                            package %s;
                            public class Scene extends com.yuanyuan.spi.scene.ScenePlugin {
                              public Scene() { super("%s", "demo", java.util.List.of("*"), Pick.class); }
                            }
                            """.formatted(pkg, code))
                    .service("com.yuanyuan.bmf.plugin.BusinessPlugin", pkg + ".Scene");
        } else {
            t.plainBusinessPlugin(pkg);
        }
        t.build(code + "-1.0.0");
    }

    @Test
    void scenePackagesAreReadFromTheirOwnClassLoaderAndMountedByConfiguration() throws Exception {
        Path plugins = plugins();
        scene(plugins, "scene-demo", "scene", true);

        SpiPackages packages = packages().load(plugins);

        assertThat(packages.status("scene-demo").orElseThrow().state()).isEqualTo(PackageStatus.State.ACTIVE);
        assertThat(packages.scenes()).singleElement().satisfies(s -> {
            assertThat(s.sceneCode()).isEqualTo("demo");
            assertThat(s.impls()).singleElement().satisfies(i -> {
                assertThat(i.implClass().getClassLoader()).isSameAs(s.loader());
                assertThat(i.point()).isSameAs(PickOneExt.class);
            });
        });
        ScenePackages scenes =
                new ScenePackages(SceneSettings.of(Map.of("2c", List.of("demo")), Map.of()), packages.scenes());
        ExtensionExecutor x = ExtensionExecutor.of(List.of(), scenes);
        BizContext biz = ExtFacts.forLine(BizIdentity.of("vsmall.2c"), Map.of(), Map.of(), 0L, 0L, null);
        // 调用期间线程上下文类加载器是包自己的
        assertThat(x.first(PickOneExt.class, biz, PickOneExt::pick)).contains("scene-demo");

        packages.disable("scene-demo");
        assertThat(x.first(PickOneExt.class, biz, PickOneExt::pick)).isEmpty();
    }

    @Test
    void scenePluginsOnlyInScenePackagesAndScenePackagesNeedOne() throws Exception {
        Path plugins = plugins();
        scene(plugins, "not-a-scene", "connector", true);
        scene(plugins, "scene-empty", "scene", false);

        SpiPackages packages = packages().load(plugins);

        assertThat(packages.status("not-a-scene").orElseThrow().state()).isEqualTo(PackageStatus.State.FAILED);
        assertThat(packages.status("not-a-scene").orElseThrow().error()).contains("plugin.type");
        assertThat(packages.status("scene-empty").orElseThrow().state()).isEqualTo(PackageStatus.State.FAILED);
        assertThat(packages.status("scene-empty").orElseThrow().error()).contains("exactly one ScenePlugin");
        assertThat(packages.scenes()).isEmpty();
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
