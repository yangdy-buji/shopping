package com.yuanyuan.spi.runtime.ext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.fixture.BadScenes;
import com.yuanyuan.spi.runtime.fixture.NoteExt;
import com.yuanyuan.spi.runtime.fixture.PickOneExt;
import com.yuanyuan.spi.runtime.fixture.Scenes;
import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** 场景包的挂载、按身份启用与停用、优先级、冲突校验（平台 SPI 计划 R4，变更 platform-spi #263–#265）。 */
class ScenePackagesTest {

    private static final Map<String, List<String>> NO_ORDER = Map.of();

    private static BizContext ctx(String identity, String... tags) {
        Map<String, String> t = new TreeMap<>();
        for (String tag : tags) {
            t.put(tag, "");
        }
        return ExtFacts.forLine(BizIdentity.of(identity), t, Map.of(), 0L, 0L, null);
    }

    private static ScenePackages scenes(
            Map<String, List<String>> enabled, Map<String, List<String>> order, ScenePlugin... plugins) {
        return ScenePackages.of(SceneSettings.of(enabled, order), List.of(plugins));
    }

    private static ExtensionExecutor executor(ScenePackages scenes) {
        return ExtensionExecutor.of(List.of(new Scenes.PlatformPick(), new Scenes.PlatformNote()), scenes);
    }

    @Test
    void sceneImplementationsRunBeforeThePlatformDefaultsAndOnlyWhenRecognized() {
        ExtensionExecutor x = executor(scenes(Map.of("2c", List.of("alpha")), NO_ORDER, new Scenes.AlphaScene()));

        assertThat(x.all(NoteExt.class, ctx("vsmall.2c", "plat.alpha"), NoteExt::note))
                .containsExactly("alpha-note", "platform-note");
        assertThat(x.first(PickOneExt.class, ctx("vsmall.2c", "plat.alpha"), PickOneExt::pick))
                .contains("alpha");
        // 识别规则不成立：场景实现不参与
        assertThat(x.all(NoteExt.class, ctx("vsmall.2c"), NoteExt::note)).containsExactly("platform-note");
        assertThat(x.first(PickOneExt.class, ctx("vsmall.2c"), PickOneExt::pick))
                .contains("platform");
    }

    @Test
    void notEnabledScenesDoNotTakePart() {
        ExtensionExecutor x = executor(scenes(Map.of(), NO_ORDER, new Scenes.AlphaScene()));

        assertThat(x.all(NoteExt.class, ctx("vsmall.2c", "plat.alpha"), NoteExt::note))
                .containsExactly("platform-note");
    }

    @Test
    void aChildIdentityCanDisableAnInheritedSceneWithoutAffectingOthers() {
        ExtensionExecutor x = executor(scenes(
                Map.of(
                        "2c",
                        List.of("alpha"),
                        "self.vsmall.2c",
                        List.of("-alpha"),
                        "dropship.self.vsmall.2c",
                        List.of("alpha")),
                NO_ORDER,
                new Scenes.AlphaScene()));

        assertThat(x.all(NoteExt.class, ctx("self.vsmall.2c", "plat.alpha"), NoteExt::note))
                .containsExactly("platform-note");
        // 停用沿身份树继承到子身份
        assertThat(x.all(NoteExt.class, ctx("voucher.self.vsmall.2c", "plat.alpha"), NoteExt::note))
                .containsExactly("platform-note");
        // 更下一级可以重新启用；兄弟身份不受影响
        assertThat(x.all(NoteExt.class, ctx("dropship.self.vsmall.2c", "plat.alpha"), NoteExt::note))
                .containsExactly("alpha-note", "platform-note");
        assertThat(x.all(NoteExt.class, ctx("s1024.vsmall.2c", "plat.alpha"), NoteExt::note))
                .containsExactly("alpha-note", "platform-note");
    }

    @Test
    void twoEnabledScenesOnAFirstMatchPointWithoutDeclaredOrderFailNamingBoth() {
        assertThatThrownBy(() -> scenes(
                        Map.of("2c", List.of("alpha", "beta")),
                        NO_ORDER,
                        new Scenes.AlphaScene(),
                        new Scenes.BetaScene()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("scene-alpha (alpha)")
                .hasMessageContaining("scene-beta (beta)")
                .hasMessageContaining("PickOneExt")
                .hasMessageContaining("enabled for 2c")
                .hasMessageContaining("shop.spi.scene-order.PickOneExt");
        // 只在子身份上同时启用也算
        assertThatThrownBy(() -> scenes(
                        Map.of("2c", List.of("alpha"), "self.vsmall.2c", List.of("beta")),
                        NO_ORDER,
                        new Scenes.AlphaScene(),
                        new Scenes.BetaScene()))
                .hasMessageContaining("enabled for self.vsmall.2c");
        // 只声明了其中一个也不行
        assertThatThrownBy(() -> scenes(
                        Map.of("2c", List.of("alpha", "beta")),
                        Map.of("PickOneExt", List.of("alpha")),
                        new Scenes.AlphaScene(),
                        new Scenes.BetaScene()))
                .hasMessageContaining("PickOneExt");
    }

    @Test
    void declaredOrderResolvesTheConflictAndDecidesWhichSceneWins() {
        ScenePackages betaFirst = scenes(
                Map.of("2c", List.of("alpha", "beta")),
                Map.of("PickOneExt", List.of("beta", "alpha")),
                new Scenes.AlphaScene(),
                new Scenes.BetaScene());
        assertThat(executor(betaFirst)
                        .first(PickOneExt.class, ctx("vsmall.2c", "plat.alpha", "plat.beta"), PickOneExt::pick))
                .contains("beta");

        ScenePackages alphaFirst = scenes(
                Map.of("2c", List.of("alpha", "beta")),
                Map.of(PickOneExt.class.getName(), List.of("alpha", "beta")),
                new Scenes.AlphaScene(),
                new Scenes.BetaScene());
        assertThat(executor(alphaFirst)
                        .first(PickOneExt.class, ctx("vsmall.2c", "plat.alpha", "plat.beta"), PickOneExt::pick))
                .contains("alpha");
        // 只命中 beta 的请求仍是 beta（先后只在都命中时起作用）
        assertThat(executor(alphaFirst).first(PickOneExt.class, ctx("vsmall.2c", "plat.beta"), PickOneExt::pick))
                .contains("beta");
    }

    @Test
    void scenesEnabledOnDisjointIdentitiesDoNotConflict() {
        ExtensionExecutor x = executor(scenes(
                Map.of("self.vsmall.2c", List.of("alpha"), "s1024.vsmall.2c", List.of("beta")),
                NO_ORDER,
                new Scenes.AlphaScene(),
                new Scenes.BetaScene()));

        assertThat(x.first(PickOneExt.class, ctx("self.vsmall.2c", "plat.alpha", "plat.beta"), PickOneExt::pick))
                .contains("alpha");
        assertThat(x.first(PickOneExt.class, ctx("s1024.vsmall.2c", "plat.alpha", "plat.beta"), PickOneExt::pick))
                .contains("beta");
        assertThat(x.first(PickOneExt.class, ctx("vsmall.2c", "plat.alpha", "plat.beta"), PickOneExt::pick))
                .contains("platform");
    }

    @Test
    void enablingASceneWithoutAPackageFailsStartup() {
        assertThatThrownBy(() -> scenes(Map.of("2c", List.of("alpha", "gift")), NO_ORDER, new Scenes.AlphaScene()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without an active scene package")
                .hasMessageContaining("gift");
        assertThatThrownBy(() -> scenes(Map.of("2c", List.of("-gift")), NO_ORDER))
                .hasMessageContaining("gift");
        assertThatThrownBy(() -> SceneSettings.of(Map.of("2c", List.of("Gift!")), NO_ORDER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aDisabledPackageStopsBeingSelected() {
        AtomicBoolean active = new AtomicBoolean(true);
        ScenePlugin alpha = new Scenes.AlphaScene();
        ScenePackages.Scene scene = ScenePackages.read(
                alpha.getName(), List.of(alpha), alpha.getClass().getClassLoader(), active::get);
        ExtensionExecutor x =
                executor(new ScenePackages(SceneSettings.of(Map.of("2c", List.of("alpha")), NO_ORDER), List.of(scene)));

        assertThat(x.first(PickOneExt.class, ctx("vsmall.2c", "plat.alpha"), PickOneExt::pick))
                .contains("alpha");
        active.set(false);
        assertThat(x.first(PickOneExt.class, ctx("vsmall.2c", "plat.alpha"), PickOneExt::pick))
                .contains("platform");
    }

    @Test
    void scenesAreMountedOnTheRootsOfConfiguredIdentities() {
        ScenePackages s = scenes(Map.of("self.vsmall.2c", List.of("alpha")), NO_ORDER, new Scenes.AlphaScene());
        assertThat(s.plugins()).singleElement().satisfies(p -> {
            assertThat(p.getName()).isEqualTo("scene-alpha");
            assertThat(p.getSupportedBizCodes()).isEqualTo(Set.of("2c"));
        });
        assertThat(s.packageCodes()).containsExactly("scene-alpha");
        assertThat(new Scenes.AlphaPick().test(null))
                .as("unbound scene extensions are never selected")
                .isFalse();
    }

    @Test
    void malformedScenePackagesAreRejectedWhenRead() {
        Map<Supplier<ScenePlugin>, String> cases = new java.util.LinkedHashMap<>();
        cases.put(BadScenes.BadCode::new, "invalid scene code");
        cases.put(BadScenes.NoRecognition::new, "recognition rules are required");
        cases.put(BadScenes.BadRecognition::new, "nonsense");
        cases.put(BadScenes.ExtraPlainExtension::new, "expected 1 extensions");
        cases.put(BadScenes.MissingAnnotation::new, "without @Extension");
        cases.put(BadScenes.WrongPoint::new, "does not implement");
        cases.put(BadScenes.OutsidePoint::new, "must be a contract under com.yuanyuan.spi");
        cases.put(BadScenes.PriorityTooLarge::new, "priority must be in");
        cases.put(BadScenes.Duplicate::new, "duplicate extension");
        cases.forEach((plugin, message) -> {
            ScenePlugin p = plugin.get();
            assertThatThrownBy(() -> ScenePackages.read(
                            p.getName(), List.of(p), getClass().getClassLoader(), () -> true))
                    .as(p.getClass().getSimpleName())
                    .hasMessageContaining(message);
        });
        assertThatThrownBy(() ->
                        ScenePackages.read("scene-none", List.of(), getClass().getClassLoader(), () -> true))
                .hasMessageContaining("exactly one ScenePlugin");
    }

    @Test
    void twoPackagesCannotProvideTheSameScene() {
        assertThatThrownBy(() -> scenes(Map.of(), NO_ORDER, new Scenes.AlphaScene(), new BadScenes.AlphaAgain()))
                .hasMessageContaining("scene alpha is provided by two packages");
    }

    @Test
    void scenesMustBeAListOfCodes() {
        assertThatThrownBy(() -> SceneSettings.fromIdentities(Map.of("2c", Map.of("scenes", "gift")), NO_ORDER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be a list");
        assertThatThrownBy(() -> SceneSettings.of(Map.of(), Map.of("PickOneExt", List.of("a", "a"))))
                .hasMessageContaining("twice");
        SceneSettings s = SceneSettings.fromIdentities(
                Map.of("2c", Map.of("scenes", List.of("gift")), "vsmall.2c", Map.of("settings", Map.of())), NO_ORDER);
        assertThat(s.enabled(BizIdentity.of("self.vsmall.2c"))).containsExactly("gift");
        assertThat(s.referencedScenes()).containsExactly("gift");
        assertThat(SceneSettings.none().roots()).containsExactly("2c");
        assertThatThrownBy(() -> ExtensionOrdering.scene(
                        ExtensionOrdering.MAX_RANK, 0, com.yuanyuan.spi.ext.ExtensionMatch.parse("*")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExtensionOrdering.scene(0, -1, com.yuanyuan.spi.ext.ExtensionMatch.parse("*")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
