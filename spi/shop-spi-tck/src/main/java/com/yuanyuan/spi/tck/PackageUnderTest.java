package com.yuanyuan.spi.tck;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.spi.CapabilityProvider;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 被测的包：构建产物里的清单（{@code target/plugin/<code>-<版本>/} 的 {@code plugin-manifest.json}、{@code plugin.properties}），
 * 本模块编译出的类（{@code target/classes}）与按服务登记实例化出的提供方、{@link BusinessPlugin}。
 *
 * <p>只认本模块 {@code target/classes/META-INF/services/} 里登记的类（与运行时只认包自己加载的类同义），不经 ServiceLoader 扫整个
 * 测试 classpath。
 *
 * @param code 包 code（{@code plugin-manifest.json} 的 {@code installId}）
 * @param version 包版本
 * @param type {@code plugin.type}
 * @param critical {@code plugin.critical}
 * @param spiRequires {@code plugin.spiRequires}（分号分隔）
 * @param packageDir 包目录（产物）；单元测试的夹具可为 null
 * @param classes 本模块的类（ArchUnit 导入）
 * @param providers 登记的提供方实例
 * @param businessPlugins 登记的 {@link BusinessPlugin} 实例
 * @param loadErrors 登记了但找不到或实例化失败的类
 */
public record PackageUnderTest(
        String code,
        String version,
        String type,
        boolean critical,
        List<String> spiRequires,
        Path packageDir,
        JavaClasses classes,
        List<CapabilityProvider> providers,
        List<BusinessPlugin> businessPlugins,
        List<String> loadErrors) {

    /** 产物目录：{@code target/plugin/<code>-<版本>/}（plugins/pom.xml 的 profile 经 surefire 系统属性传入）。 */
    public static final String PACKAGE_DIR_PROPERTY = "shop.tck.package-dir";
    /** 本模块的类目录：{@code target/classes}。 */
    public static final String CLASSES_DIR_PROPERTY = "shop.tck.classes-dir";

    static final String PROPERTIES_FILE = "plugin.properties";
    static final String MANIFEST_FILE = "plugin-manifest.json";
    static final String PROVIDER_SERVICE = "META-INF/services/" + CapabilityProvider.class.getName();
    static final String PLUGIN_SERVICE = "META-INF/services/" + BusinessPlugin.class.getName();

    private static final Pattern INSTALL_ID = Pattern.compile("\"installId\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern VERSION = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]*)\"");

    public PackageUnderTest {
        spiRequires = List.copyOf(spiRequires);
        providers = List.copyOf(providers);
        businessPlugins = List.copyOf(businessPlugins);
        loadErrors = List.copyOf(loadErrors);
    }

    public PackageUnderTest withRequires(List<String> requires) {
        return new PackageUnderTest(
                code, version, type, critical, requires, packageDir, classes, providers, businessPlugins, loadErrors);
    }

    public PackageUnderTest withClasses(JavaClasses other) {
        return new PackageUnderTest(
                code, version, type, critical, spiRequires, packageDir, other, providers, businessPlugins, loadErrors);
    }

    public PackageUnderTest withPlugins(List<BusinessPlugin> plugins) {
        return new PackageUnderTest(
                code, version, type, critical, spiRequires, packageDir, classes, providers, plugins, loadErrors);
    }

    /** 按 plugins/pom.xml 的 profile 传入的系统属性加载（TCK 在 package 之后的 {@code plugin-tck} 执行里运行）。 */
    public static PackageUnderTest fromSystemProperties() {
        String packageDir = System.getProperty(PACKAGE_DIR_PROPERTY);
        String classesDir = System.getProperty(CLASSES_DIR_PROPERTY);
        if (packageDir == null || classesDir == null) {
            throw new IllegalStateException("TCK needs system properties " + PACKAGE_DIR_PROPERTY + " and "
                    + CLASSES_DIR_PROPERTY + ": run it through the plugin-tck execution of plugins/pom.xml "
                    + "(mvn verify on the package module), after the package phase");
        }
        return load(
                Path.of(packageDir), Path.of(classesDir), Thread.currentThread().getContextClassLoader());
    }

    /** 读包目录里的清单，按 {@code classesDir} 里的服务登记用 {@code loader} 实例化。 */
    public static PackageUnderTest load(Path packageDir, Path classesDir, ClassLoader loader) {
        if (!Files.isDirectory(packageDir)) {
            throw new IllegalStateException("package directory " + packageDir
                    + " does not exist: the TCK runs after the package phase (bmf-repackage)");
        }
        String code = null;
        String version = null;
        Path manifest = packageDir.resolve(MANIFEST_FILE);
        if (Files.isRegularFile(manifest)) {
            String json = read(manifest);
            code = group(INSTALL_ID, json);
            version = group(VERSION, json);
        }
        Properties properties = new Properties();
        Path file = packageDir.resolve(PROPERTIES_FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                properties.load(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        List<String> requires = Arrays.stream(
                        properties.getProperty("plugin.spiRequires", "").split(";"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        List<String> errors = new ArrayList<>();
        List<CapabilityProvider> providers =
                instantiate(classesDir.resolve(PROVIDER_SERVICE), CapabilityProvider.class, loader, errors);
        List<BusinessPlugin> plugins =
                instantiate(classesDir.resolve(PLUGIN_SERVICE), BusinessPlugin.class, loader, errors);
        return new PackageUnderTest(
                code,
                version,
                blankToNull(properties.getProperty("plugin.type")),
                "true"
                        .equalsIgnoreCase(properties
                                .getProperty("plugin.critical", "false")
                                .trim()),
                requires,
                packageDir,
                new ClassFileImporter().importPath(classesDir),
                providers,
                plugins,
                errors);
    }

    /** 服务登记文件里的类名（去掉注释与空行）。 */
    static List<String> serviceNames(Path file) {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        return read(file)
                .lines()
                .map(line -> {
                    int hash = line.indexOf('#');
                    return (hash >= 0 ? line.substring(0, hash) : line).trim();
                })
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static <T> List<T> instantiate(Path file, Class<T> type, ClassLoader loader, List<String> errors) {
        List<T> out = new ArrayList<>();
        for (String name : serviceNames(file)) {
            try {
                Class<?> c = Class.forName(name, true, loader);
                if (!type.isAssignableFrom(c)) {
                    errors.add(name + " is registered as " + type.getSimpleName() + " but does not implement it");
                    continue;
                }
                out.add(type.cast(c.getDeclaredConstructor().newInstance()));
            } catch (ClassNotFoundException e) {
                errors.add(name + " is registered as " + type.getSimpleName() + " but the class does not exist");
            } catch (NoSuchMethodException e) {
                errors.add(name + " has no public no-arg constructor (ServiceLoader needs one)");
            } catch (InvocationTargetException e) {
                errors.add(name + " constructor failed: " + e.getCause());
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                errors.add(name + " cannot be instantiated: " + e);
            }
        }
        return out;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String group(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? blankToNull(m.group(1)) : null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
