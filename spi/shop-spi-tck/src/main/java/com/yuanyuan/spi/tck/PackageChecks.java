package com.yuanyuan.spi.tck;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiContract;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * TCK 的各项检查（平台 SPI 计划 R5，变更 platform-spi #232–#236）。每项返回违规说明，空表示通过；{@link PackageTck} 逐项断言。
 *
 * <p>写成返回列表的纯函数，是为了在 TCK 自己的单测里用故意违规的夹具证明每一项都会失败（{@code PackageChecksTest}）。
 */
public final class PackageChecks {

    /** 包的类只能放在这三个命名空间之一的某个子包下（平台的 ArchUnit 规则据此禁止平台引用包里的类）。 */
    public static final List<String> PACKAGE_NAMESPACES =
            List.of("com.yuanyuan.plugin.", "com.yuanyuan.scene.", "com.yuanyuan.testplugin.");

    /** 包类型（bmf-repackage 的 {@code pluginType}）。 */
    public static final Set<String> TYPES = Set.of("connector", "biz", "scene");

    private static final Pattern CODE = Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$");

    /**
     * 包代码可以用的 {@code com.yuanyuan} 类：契约（{@code com.yuanyuan.spi}，运行时与 TCK 除外）、运行时按类共享的值对象、bmf。
     * 与运行时的共享白名单（{@code SpiRuntimeProperties.SHARED_PACKAGES} 加 bmf 内置）同口径；其余 com.yuanyuan 类不共享，包里用到时
     * 会悄悄从平台加载（白名单外、包里没带），所以在构建期拦下。
     */
    private static final List<String> ALLOWED_PLATFORM_PREFIXES =
            List.of("com.yuanyuan.spi.", "com.yuanyuan.common.model.", "com.yuanyuan.bmf.");

    private static final Set<String> ALLOWED_PLATFORM_CLASSES =
            Set.of("com.yuanyuan.common.Money", "com.yuanyuan.common.Quantity");

    /**
     * 随包私有的支持库（变更 iteration-5 #843）：包名前缀 → 包 {@code lib/} 里 jar 文件名前缀。这些类不在共享白名单里，运行时由包自己的
     * 类加载器从 {@code lib/} 加载，所以包引用它们时 {@code lib/} 里必须带着这个 jar（写成 provided 或漏列 privateArtifacts 会在运行时
     * {@code NoClassDefFoundError}）。与 {@link #ALLOWED_PLATFORM_PREFIXES}（从平台共享）是两回事。
     */
    static final Map<String, String> BUNDLED_LIBRARIES = Map.of("com.yuanyuan.pluginkit.", "shop-plugin-kit-");

    private static final List<String> FORBIDDEN_SPI_PREFIXES =
            List.of("com.yuanyuan.spi.runtime.", "com.yuanyuan.spi.tck.");

    private PackageChecks() {}

    /** 清单：code、版本、类型、契约范围写法、plugin.jar。 */
    public static List<String> manifest(PackageUnderTest pkg) {
        List<String> out = new ArrayList<>();
        if (pkg.code() == null || !CODE.matcher(pkg.code()).matches()) {
            out.add("plugin-manifest.json installId (package code) must be lowercase letters, digits and hyphens: "
                    + pkg.code());
        }
        if (pkg.version() == null) {
            out.add("plugin-manifest.json has no version");
        }
        if (pkg.type() == null || !TYPES.contains(pkg.type())) {
            out.add("plugin.type must be one of " + new TreeSet<>(TYPES) + ": " + pkg.type());
        }
        for (String entry : pkg.spiRequires()) {
            if (VersionRanges.parse(entry).isEmpty()) {
                out.add("plugin.spiRequires entry must be shop-spi-<capability>:<Maven range> such as "
                        + "shop-spi-payment:[1.0,2.0): " + entry);
            }
        }
        if (pkg.packageDir() != null && !Files.isRegularFile(pkg.packageDir().resolve("plugin.jar"))) {
            out.add("package directory " + pkg.packageDir() + " has no plugin.jar");
        }
        return out;
    }

    /** 服务登记：登记的类都存在、实现了对应接口、有无参构造且构造不抛异常。 */
    public static List<String> services(PackageUnderTest pkg) {
        return pkg.loadErrors();
    }

    /** 恰好一个 {@link BusinessPlugin}（插件管理的加载单位），名字等于包 code。 */
    public static List<String> businessPlugin(PackageUnderTest pkg) {
        List<String> out = new ArrayList<>();
        List<BusinessPlugin> plugins = pkg.businessPlugins();
        if (plugins.size() != 1) {
            out.add("a package registers exactly one BusinessPlugin in META-INF/services/"
                    + BusinessPlugin.class.getName() + ", found " + plugins.size());
        }
        for (BusinessPlugin plugin : plugins) {
            if (pkg.code() != null && !pkg.code().equals(plugin.getName())) {
                out.add(plugin.getClass().getName() + " name " + plugin.getName() + " must equal the package code "
                        + pkg.code() + " (setName in its constructor)");
            }
        }
        return out;
    }

    /**
     * 包名：所有类在同一个包根（{@code com.yuanyuan.plugin|scene|testplugin.<名>}）下。不能放在共享白名单的包里（类会从平台加载），
     * 也不能放在平台的包里。
     */
    public static List<String> namespace(PackageUnderTest pkg) {
        List<String> out = new ArrayList<>();
        Set<String> roots = new TreeSet<>();
        for (JavaClass c : pkg.classes()) {
            String root = packageRoot(c.getName());
            if (root == null) {
                out.add(c.getName() + " must live under one of " + PACKAGE_NAMESPACES
                        + " (such as com.yuanyuan.plugin.<code without hyphens>)");
            } else {
                roots.add(root);
            }
        }
        if (roots.size() > 1) {
            out.add("all classes of a package share one package root, found " + roots);
        }
        return out;
    }

    /**
     * 依赖：包的类只能用 JDK、第三方库、契约（{@code com.yuanyuan.spi}，运行时与 TCK 除外）、{@code Money}、{@code Quantity}、
     * {@code com.yuanyuan.common.model}、bmf、自己包根下的类与 {@code lib/} 里带着的支持库（{@link #BUNDLED_LIBRARIES}）；不能用平台其他类与别的包。
     */
    public static List<String> dependencies(PackageUnderTest pkg) {
        Set<String> out = new LinkedHashSet<>();
        Set<String> bundled = bundledLibraries(pkg.packageDir());
        for (JavaClass c : pkg.classes()) {
            String ownRoot = packageRoot(c.getName());
            for (Dependency d : c.getDirectDependenciesFromSelf()) {
                String target = d.getTargetClass().getBaseComponentType().getName();
                if (!allowedTarget(target, ownRoot, bundled)) {
                    String hint = BUNDLED_LIBRARIES.keySet().stream().anyMatch(target::startsWith)
                            ? " (support library must be bundled: a normal dependency listed in privateArtifacts, so lib/"
                                    + " contains its jar)"
                            : "";
                    out.add(c.getName() + " depends on " + target + " (" + d.getDescription() + ")" + hint);
                }
            }
        }
        return List.copyOf(out);
    }

    /** 包 {@code lib/} 里带着的支持库（{@link #BUNDLED_LIBRARIES} 的包名前缀）；没有产物目录（单元测试夹具）时为空。 */
    static Set<String> bundledLibraries(Path packageDir) {
        if (packageDir == null || !Files.isDirectory(packageDir.resolve("lib"))) {
            return Set.of();
        }
        Set<String> jars = new TreeSet<>();
        try (Stream<Path> files = Files.list(packageDir.resolve("lib"))) {
            files.map(f -> f.getFileName().toString())
                    .filter(n -> n.endsWith(".jar"))
                    .forEach(jars::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Set<String> out = new TreeSet<>();
        BUNDLED_LIBRARIES.forEach((pkgPrefix, jarPrefix) -> {
            if (jars.stream().anyMatch(n -> n.startsWith(jarPrefix))) {
                out.add(pkgPrefix);
            }
        });
        return out;
    }

    /** 描述：能取到、名称非空、两次取值一致；同一契约下提供方 code 唯一。 */
    public static List<String> descriptors(PackageUnderTest pkg) {
        List<String> out = new ArrayList<>();
        Map<String, String> codes = new HashMap<>();
        for (CapabilityProvider p : pkg.providers()) {
            String name = p.getClass().getName();
            Optional<ProviderDescriptor> d = descriptor(p, out);
            if (d.isEmpty()) {
                continue;
            }
            if (d.get().name().isBlank()) {
                out.add(name + " descriptor name must not be blank");
            }
            Optional<ProviderDescriptor> again = descriptor(p, new ArrayList<>());
            if (again.isEmpty() || !again.get().equals(d.get())) {
                out.add(name + " descriptor() must return the same value every time");
            }
            Set<Class<?>> contracts = contractsOf(p.getClass());
            for (Class<?> contract : contracts.isEmpty() ? Set.<Class<?>>of(CapabilityProvider.class) : contracts) {
                String key = contract.getName() + "#" + d.get().code();
                String clash = codes.putIfAbsent(key, name);
                if (clash != null) {
                    out.add("provider code " + d.get().code() + " of " + contract.getSimpleName() + " is used by both "
                            + clash + " and " + name);
                }
            }
        }
        return out;
    }

    /**
     * 契约版本：实现的每个契约（带 {@link SpiContract} 的接口）在 {@code plugin.spiRequires} 里都有 {@code shop-spi-<能力>} 一项，
     * 编译所用的契约版本在范围内；描述里的 {@code contractVersion} 在范围内、主版本与契约相同、不高于契约版本。没有实现任何契约的
     * 提供方（如模板包的探针）不要求声明。
     */
    public static List<String> contractVersions(PackageUnderTest pkg) {
        List<String> out = new ArrayList<>();
        List<VersionRanges.Requirement> requirements = pkg.spiRequires().stream()
                .map(VersionRanges::parse)
                .flatMap(Optional::stream)
                .toList();
        for (CapabilityProvider p : pkg.providers()) {
            Optional<ProviderDescriptor> d = descriptor(p, new ArrayList<>());
            for (Class<?> contract : contractsOf(p.getClass())) {
                SpiContract spec = contract.getAnnotation(SpiContract.class);
                String artifact = "shop-spi-" + spec.capability();
                List<VersionRanges.Requirement> matching = requirements.stream()
                        .filter(r -> r.artifact().equals(artifact))
                        .toList();
                String who = p.getClass().getName() + " implements " + contract.getSimpleName() + " " + spec.version();
                if (matching.isEmpty()) {
                    out.add(who + " but plugin.spiRequires has no " + artifact
                            + ":<range> (bmf-repackage spiRequires in the package POM)");
                    continue;
                }
                if (matching.size() > 1) {
                    out.add("plugin.spiRequires declares " + artifact + " more than once: " + matching);
                }
                for (VersionRanges.Requirement r : matching) {
                    if (!VersionRanges.inRange(spec.version(), r.range())) {
                        out.add(who + " which is outside " + r);
                    }
                    if (d.isEmpty()) {
                        continue;
                    }
                    String declared = d.get().contractVersion();
                    if (!VersionRanges.inRange(declared, r.range())) {
                        out.add(p.getClass().getName() + " descriptor contractVersion " + declared + " is outside "
                                + r);
                    }
                    if (d.get().contractMajor() != major(spec.version())) {
                        out.add(p.getClass().getName() + " descriptor contractVersion " + declared
                                + " has a different major version than " + contract.getSimpleName() + " "
                                + spec.version());
                    } else if (VersionRanges.compare(declared, spec.version()) > 0) {
                        out.add(p.getClass().getName() + " descriptor contractVersion " + declared
                                + " is newer than the contract it was built against (" + contract.getSimpleName()
                                + " " + spec.version() + ")");
                    }
                }
            }
        }
        return out;
    }

    /**
     * 能力声明与端口一致（SPI 规范页「能力提供方的统一外形」）：按各契约的 {@link ContractSpec} 校验，见其说明。没有实现任何契约的
     * 提供方不能声明能力。
     */
    public static List<String> capabilities(PackageUnderTest pkg, Collection<ContractSpec<?>> specs) {
        List<String> out = new ArrayList<>();
        Map<Class<?>, ContractSpec<?>> byContract = new HashMap<>();
        for (ContractSpec<?> spec : specs) {
            byContract.put(spec.contract(), spec);
        }
        for (CapabilityProvider p : pkg.providers()) {
            Optional<ProviderDescriptor> d = descriptor(p, new ArrayList<>());
            if (d.isEmpty()) {
                continue;
            }
            String name = p.getClass().getName();
            Set<String> declared = d.get().capabilities();
            Set<Class<?>> contracts = contractsOf(p.getClass());
            Set<String> known = new LinkedHashSet<>();
            for (Class<?> contract : contracts) {
                ContractSpec<?> spec = byContract.get(contract);
                if (spec == null) {
                    continue;
                }
                known.addAll(spec.capabilities());
                checkPorts(p, spec, declared, out);
            }
            for (String capability : declared) {
                if (!known.contains(capability)) {
                    out.add(name + " declares capability " + capability + " that "
                            + (contracts.isEmpty()
                                    ? "no contract defines (it implements no @SpiContract interface)"
                                    : "is not in the TCK spec of " + simpleNames(contracts)
                                            + " (override PackageTck.contractSpecs with the contract's ContractSpec)"));
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <P extends CapabilityProvider> void checkPorts(
            CapabilityProvider provider, ContractSpec<P> spec, Set<String> declared, List<String> out) {
        P p = (P) provider;
        String name = provider.getClass().getName();
        for (ContractSpec.Port<P> port : spec.ports()) {
            boolean present;
            try {
                present = port.presentOn(p);
            } catch (RuntimeException | LinkageError e) {
                out.add(name + " port " + port.name() + "() failed: " + e);
                continue;
            }
            Set<String> mine = new TreeSet<>(port.capabilities());
            mine.retainAll(declared);
            if (!present && !mine.isEmpty()) {
                out.add(name + " declares " + mine + " but does not provide port " + port.name() + "()");
            }
            if (present && mine.isEmpty()) {
                out.add(name + " provides port " + port.name() + "() but declares none of "
                        + new TreeSet<>(port.capabilities()));
            }
        }
    }

    /** 实现类实现的所有契约（带 {@link SpiContract} 的接口，含继承来的），与运行时同口径。 */
    public static Set<Class<?>> contractsOf(Class<?> type) {
        Set<Class<?>> out = new LinkedHashSet<>();
        Deque<Class<?>> todo = new ArrayDeque<>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            todo.addAll(List.of(c.getInterfaces()));
        }
        while (!todo.isEmpty()) {
            Class<?> i = todo.pop();
            if (i.isAnnotationPresent(SpiContract.class)) {
                out.add(i);
            }
            todo.addAll(List.of(i.getInterfaces()));
        }
        return out;
    }

    /** 类名所在的包根（{@code com.yuanyuan.plugin.<名>}），不在包命名空间下时为 null。 */
    static String packageRoot(String className) {
        for (String ns : PACKAGE_NAMESPACES) {
            if (className.startsWith(ns)) {
                int dot = className.indexOf('.', ns.length());
                return dot < 0 ? null : className.substring(0, dot + 1);
            }
        }
        return null;
    }

    static boolean allowedTarget(String target, String ownRoot) {
        return allowedTarget(target, ownRoot, Set.of());
    }

    /** bundled：包 {@code lib/} 里带着的支持库包名前缀（{@link #bundledLibraries}）。 */
    static boolean allowedTarget(String target, String ownRoot, Set<String> bundled) {
        if (!target.startsWith("com.yuanyuan.")) {
            return true;
        }
        if (ownRoot != null && target.startsWith(ownRoot)) {
            return true;
        }
        if (bundled.stream().anyMatch(target::startsWith)) {
            return true;
        }
        if (FORBIDDEN_SPI_PREFIXES.stream().anyMatch(target::startsWith)) {
            return false;
        }
        String outer = target.contains("$") ? target.substring(0, target.indexOf('$')) : target;
        return ALLOWED_PLATFORM_CLASSES.contains(outer)
                || ALLOWED_PLATFORM_PREFIXES.stream().anyMatch(target::startsWith);
    }

    private static Optional<ProviderDescriptor> descriptor(CapabilityProvider p, List<String> out) {
        try {
            ProviderDescriptor d = p.descriptor();
            if (d == null) {
                out.add(p.getClass().getName() + " descriptor() returned null");
            }
            return Optional.ofNullable(d);
        } catch (RuntimeException | LinkageError e) {
            out.add(p.getClass().getName() + " descriptor() failed: " + e);
            return Optional.empty();
        }
    }

    private static int major(String version) {
        int dot = version.indexOf('.');
        return Integer.parseInt(dot < 0 ? version : version.substring(0, dot));
    }

    private static String simpleNames(Set<Class<?>> types) {
        return types.stream().map(Class::getSimpleName).sorted().toList().toString();
    }
}
