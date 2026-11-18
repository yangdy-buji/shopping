package com.yuanyuan.spi.tck.scene;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import com.yuanyuan.bmf.spec.Spi;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.ExtensionMatch;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.scene.SceneExtension;
import com.yuanyuan.spi.scene.ScenePlugin;
import com.yuanyuan.spi.tck.PackageTck;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;

/**
 * 场景包的契约测试（平台 SPI 计划 R4，变更 platform-spi #266）：在 {@link PackageTck} 的通用检查之外，校验场景包的清单与实现。场景包的
 * {@code *TckTest} 继承本类。
 *
 * <ul>
 *   <li>{@code plugin.type=scene}；唯一的 {@code BusinessPlugin} 是 {@link ScenePlugin}，场景编码合法、识别规则非空且能解析，不声明业务身份
 *       （挂载与启用由运行时按配置决定）。
 *   <li>实现：bmf 按声明实例化出的数量与声明相同；每个都继承 {@link SceneExtension}、带 {@link Extension}、实现了声明的扩展点；扩展点是
 *       {@code com.yuanyuan.spi} 下带 {@link ExtensionPointSpec} 的接口（共享白名单里，平台与包是同一个接口）；priority 在 [0, 32768)；同一扩展点上
 *       match + priority 不重复；包代码不自己绑定（绑定前不会被选中）。
 *   <li>识别规则与实现引用的标签、属性 code 都是已预置的平台定义（在主仓库构建时按 {@code db/migration} 核对，找不到迁移目录时跳过）。
 * </ul>
 */
public abstract class ScenePackageTck extends PackageTck {

    private static final Pattern SEEDED = Pattern.compile("\\('(plat\\.[a-z_]+)', 'PLATFORM'");
    private static final int MAX_PRIORITY = 1 << 15;

    private ScenePlugin scene() {
        List<BusinessPlugin> plugins = packageUnderTest().businessPlugins();
        assertThat(plugins).as("BusinessPlugin").hasSize(1);
        assertThat(plugins.get(0)).as("the BusinessPlugin of a scene package").isInstanceOf(ScenePlugin.class);
        return (ScenePlugin) plugins.get(0);
    }

    @Test
    public void manifestTypeIsScene() {
        assertThat(packageUnderTest().type()).as("plugin.type").isEqualTo("scene");
    }

    @Test
    public void sceneDeclaresCodeAndRecognitionAndNoBusinessIdentity() {
        ScenePlugin scene = scene();
        assertThat(scene.sceneCode()).matches(ScenePlugin.SCENE_CODE);
        assertThat(scene.recognition()).as("recognition rules").isNotEmpty();
        scene.recognition().forEach(ExtensionMatch::parse);
        assertThat(scene.getSupportedBizCodes())
                .as("scene packages are mounted by configuration, not by declared identities")
                .isEmpty();
    }

    @Test
    public void extensionsAreBoundableSceneExtensionsOfSharedPoints() {
        ScenePlugin scene = scene();
        scene.initialize(EnvEnum.UNKNOWN, new LinkedMultiValueMap<>());
        Set<Spi> extensions = scene.getAllSpiExtensions();
        assertThat(extensions)
                .as("extensions created by bmf")
                .hasSize(scene.extensionClasses().size());
        List<String> errors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Spi spi : extensions) {
            String name = spi.getClass().getName();
            if (!(spi instanceof SceneExtension ext)) {
                errors.add(name + " must extend " + SceneExtension.class.getName());
                continue;
            }
            if (ext.binding() != null) {
                errors.add(name + " must not bind itself (the runtime binds scene extensions)");
            }
            Extension e = spi.getClass().getAnnotation(Extension.class);
            if (e == null) {
                errors.add(name + " has no @Extension");
                continue;
            }
            Class<? extends ExtensionPoint> point = e.point();
            if (!point.isInstance(spi)) {
                errors.add(name + " does not implement " + point.getName());
            }
            if (!point.isInterface() || point.getAnnotation(ExtensionPointSpec.class) == null) {
                errors.add(point.getName() + " must be an interface with @ExtensionPointSpec");
            }
            if (!point.getName().startsWith("com.yuanyuan.spi.")) {
                errors.add(point.getName() + " must be a contract under com.yuanyuan.spi (shared with the platform)");
            }
            if (e.priority() < 0 || e.priority() >= MAX_PRIORITY) {
                errors.add(name + " priority must be in [0, " + MAX_PRIORITY + ")");
            }
            ExtensionMatch.parse(e.match());
            if (!seen.add(point.getName() + "|" + e.match() + "#" + e.priority())) {
                errors.add("duplicate extension on " + point.getSimpleName() + ": " + name);
            }
        }
        assertThat(errors).as("scene extensions").isEmpty();
    }

    @Test
    public void referencedCodesAreSeededPlatformDefinitions() {
        Path migrations = migrations();
        Assumptions.assumeTrue(
                migrations != null, "db/migration not found (package built outside the main repository)");
        Set<String> seeded = seeded(migrations);
        ScenePlugin scene = scene();
        Set<String> referenced = new TreeSet<>();
        scene.recognition()
                .forEach(r -> referenced.addAll(ExtensionMatch.parse(r).referencedCodes()));
        for (Class<?> type : scene.extensionClasses()) {
            Extension e = type.getAnnotation(Extension.class);
            if (e != null) {
                referenced.addAll(ExtensionMatch.parse(e.match()).referencedCodes());
            }
        }
        assertThat(seeded).as("codes referenced by scene " + scene.sceneCode()).containsAll(referenced);
    }

    private static Path migrations() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("db/migration");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

    private static Set<String> seeded(Path migrations) {
        Set<String> codes = new HashSet<>();
        try (Stream<Path> files = Files.list(migrations)) {
            for (Path f : files.toList()) {
                Matcher m = SEEDED.matcher(Files.readString(f));
                while (m.find()) {
                    codes.add(m.group(1));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return codes;
    }
}
