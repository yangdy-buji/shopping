package com.yuanyuan.spi.runtime.ext;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.spi.runtime.fixture.PickOneExt;
import com.yuanyuan.spi.runtime.fixture.TestPackages;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Spring 装配下的场景包（平台 SPI 计划 R4）：从包目录加载、按 shop.biz.identities.*.scenes 启用；配置引用缺失的场景包时启动失败。 */
class ScenePackagesWiringTest {

    @TempDir
    Path tmp;

    private Path plugins;

    @BeforeEach
    void build() throws Exception {
        plugins = Files.createDirectories(tmp.resolve("plugins"));
        for (String scene : new String[] {"demo", "other"}) {
            String pkg = "s." + scene;
            TestPackages.in(plugins)
                    .code("scene-" + scene)
                    .source(pkg + ".Pick", """
                            package %s;
                            @com.yuanyuan.spi.ext.Extension(point = com.yuanyuan.spi.runtime.fixture.PickOneExt.class, match = "*")
                            public class Pick extends com.yuanyuan.spi.scene.SceneExtension
                                implements com.yuanyuan.spi.runtime.fixture.PickOneExt {
                              public String pick() { return "%s"; }
                            }
                            """.formatted(pkg, scene))
                    .source(pkg + ".Scene", """
                            package %s;
                            public class Scene extends com.yuanyuan.spi.scene.ScenePlugin {
                              public Scene() { super("scene-%s", "%s", java.util.List.of("*"), Pick.class); }
                            }
                            """.formatted(pkg, scene, scene))
                    .service("com.yuanyuan.bmf.plugin.BusinessPlugin", pkg + ".Scene")
                    .property("plugin.type=scene")
                    .build("scene-" + scene + "-1.0.0");
        }
    }

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("shop.spi.plugins-dir=" + plugins, "shop.spi.work-dir=" + tmp.resolve("work"));
    }

    private static String pick(ExtensionExecutor x, String identity) {
        return x.first(
                        PickOneExt.class,
                        ExtFacts.forLine(BizIdentity.of(identity), Map.of(), Map.of(), 0L, 0L, null),
                        PickOneExt::pick)
                .orElse(null);
    }

    @Test
    void configuredScenesAreMountedAndFollowTheIdentityTree() {
        runner().withPropertyValues(
                        "shop.biz.identities[2c].scenes[0]=demo",
                        "shop.biz.identities[2c].scenes[1]=other",
                        "shop.biz.identities[self.vsmall.2c].scenes[0]=-demo",
                        "shop.spi.scene-order.PickOneExt[0]=other",
                        "shop.spi.scene-order.PickOneExt[1]=demo")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    ExtensionExecutor x = ctx.getBean(ExtensionExecutor.class);
                    assertThat(x.scenes().packageCodes()).containsExactlyInAnyOrder("scene-demo", "scene-other");
                    assertThat(pick(x, "vsmall.2c")).isEqualTo("other");
                    assertThat(pick(x, "self.vsmall.2c")).isEqualTo("other");
                    // 后台「合并后的配置」（R6）按场景的叠加口径展示，而不是列表整体替换
                    com.yuanyuan.spi.runtime.SpiInvoker spi = ctx.getBean(com.yuanyuan.spi.runtime.SpiInvoker.class);
                    assertThat(spi.effectiveConfig("dropship.self.vsmall.2c"))
                            .contains(new com.yuanyuan.spi.runtime.EffectiveConfig.Entry(
                                    "scenes", "other", "self.vsmall.2c"));
                    assertThat(spi.effectiveConfig("vsmall.2c"))
                            .contains(new com.yuanyuan.spi.runtime.EffectiveConfig.Entry("scenes", "demo,other", "2c"));
                    assertThat(ctx.getBean(MeterRegistry.class)
                                    .find("shop.spi.calls")
                                    .tag("plugin", "scene-other")
                                    .counter())
                            .isNotNull();
                });
    }

    @Test
    void conflictingScenesWithoutDeclaredOrderFailStartup() {
        runner().withPropertyValues("shop.biz.identities[2c].scenes[0]=demo", "shop.biz.identities[2c].scenes[1]=other")
                .run(ctx -> assertThat(ctx)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("scene-demo (demo)")
                        .hasMessageContaining("scene-other (other)"));
    }

    @Test
    void enablingASceneThatIsNotLoadedFailsStartup() {
        runner().withPropertyValues("shop.biz.identities[2c].scenes[0]=lithium")
                .run(ctx -> assertThat(ctx)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("without an active scene package")
                        .hasMessageContaining("lithium"));
    }

    @Test
    void aSceneReEnabledAfterBeingDisabledRunsItsReloadedImplementation() {
        runner().withPropertyValues("shop.biz.identities[2c].scenes[0]=demo").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            ExtensionExecutor x = ctx.getBean(ExtensionExecutor.class);
            com.yuanyuan.spi.runtime.plugin.SpiPackages packages =
                    ctx.getBean(com.yuanyuan.spi.runtime.plugin.SpiPackages.class);
            assertThat(pick(x, "vsmall.2c")).isEqualTo("demo");
            ClassLoader before = x.scenes().plugins().get(0).getClassLoader();

            packages.disable("scene-demo");
            assertThat(pick(x, "vsmall.2c")).isNull();

            assertThat(packages.enable("scene-demo")).isTrue();
            // 插件管理关掉了旧的类加载器、重新加载：挂载的场景换成新实现
            assertThat(x.scenes().plugins().get(0).getClassLoader()).isNotSameAs(before);
            assertThat(pick(x, "vsmall.2c")).isEqualTo("demo");
        });
    }
}
