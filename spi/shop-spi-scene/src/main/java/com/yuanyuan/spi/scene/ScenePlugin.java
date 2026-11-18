package com.yuanyuan.spi.scene;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.spec.BizInstance;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 场景包的声明（SPI 规范页「三种包 · 场景包」，平台 SPI 计划 R4，变更 platform-spi #260）：每个场景包有且只有一个它的子类，登记在
 * {@code META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin}（插件管理的加载单位），构造器里给出
 *
 * <ul>
 *   <li>包 code（= {@code plugin.code}，如 {@code scene-gift}）；
 *   <li>场景编码（如 {@code gift}，业务身份配置 {@code shop.biz.identities.<身份>.scenes} 里写的就是它）；
 *   <li>识别规则：一组匹配表达式（与 {@code @Extension} 同一语法），任一成立就算这个场景；
 *   <li>这个场景下各扩展点的实现（{@link SceneExtension} 子类，bmf 以「水平扩展集」{@code withSolution} 在包自己的类加载器里实例化）。
 * </ul>
 * 包的类型 {@code plugin.type=scene} 写在打包插件配置里（{@code plugin.properties}）。
 *
 * <p>它本身不声明业务身份、不会被 bmf 直接选中（{@link #isSupport} 恒为 false）：运行时读出声明后，按配置把实现挂到根身份上，
 * 每次调用按原请求的业务身份判定该场景是否启用。
 */
public abstract class ScenePlugin extends BusinessPlugin {

    /** 场景编码：小写字母、数字、连字符。 */
    public static final Pattern SCENE_CODE = Pattern.compile("[a-z][a-z0-9-]*");

    private final String sceneCode;
    private final List<String> recognition;
    private final List<Class<? extends SceneExtension>> extensionClasses;

    @SafeVarargs
    protected ScenePlugin(
            String packageCode,
            String sceneCode,
            List<String> recognition,
            Class<? extends SceneExtension>... extensions) {
        this.sceneCode = Objects.requireNonNull(sceneCode, "sceneCode");
        this.recognition = List.copyOf(recognition);
        this.extensionClasses = List.of(extensions);
        setName(Objects.requireNonNull(packageCode, "packageCode"));
        withSolution(sceneCode, 0, extensions);
    }

    /** 场景编码。 */
    public final String sceneCode() {
        return sceneCode;
    }

    /** 识别规则（任一表达式成立即命中这个场景）。 */
    public final List<String> recognition() {
        return recognition;
    }

    /** 构造器里列出的实现类。 */
    public final List<Class<? extends SceneExtension>> extensionClasses() {
        return extensionClasses;
    }

    /** 不按业务身份直接被 bmf 选中：由运行时按配置挂载。 */
    @Override
    public final boolean isSupport(BizInstance bizInstance) {
        return false;
    }
}
