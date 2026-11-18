package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CapabilityProvider;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.slf4j.Logger;
import org.springframework.context.ApplicationContextAware;
import org.springframework.util.MultiValueMap;

/** 单测用：编译源码并按 bmf-repackage 的目录结构生成一个包（plugin.jar、lib/、plugin.properties、plugin-manifest.json）。 */
public final class TestPackages {

    private final Path root;
    private final Map<String, String> sources = new LinkedHashMap<>();
    private final Map<String, String> resources = new LinkedHashMap<>();
    private final List<String> properties = new ArrayList<>();
    private String code = "pkg";
    private String version = "1.0.0";

    private TestPackages(Path root) {
        this.root = root;
    }

    public static TestPackages in(Path root) {
        return new TestPackages(root);
    }

    public TestPackages code(String code) {
        this.code = code;
        return this;
    }

    public TestPackages version(String version) {
        this.version = version;
        return this;
    }

    public TestPackages source(String className, String source) {
        sources.put(className, source);
        return this;
    }

    public TestPackages service(String serviceInterface, String... impls) {
        resources.merge("META-INF/services/" + serviceInterface, String.join("\n", impls) + "\n", (a, b) -> a + b);
        return this;
    }

    public TestPackages property(String line) {
        properties.add(line);
        return this;
    }

    /** 一个最简单的 BusinessPlugin（插件管理要求每个包至少一个）。 */
    public TestPackages plainBusinessPlugin(String pkg) {
        String cls = pkg + ".Plugin";
        source(
                cls,
                "package " + pkg + ";\npublic class Plugin extends com.yuanyuan.bmf.plugin.BusinessPlugin {\n"
                        + "  public Plugin() { setName(\"" + code + "\"); }\n}\n");
        return service("com.yuanyuan.bmf.plugin.BusinessPlugin", cls);
    }

    /** 一个 PingProvider 实现：ping 返回 {@code <code>:<text>}，构造器体可插入代码。 */
    public TestPackages pingProvider(String pkg, String providerCode, String constructorBody, String chargeBody) {
        String cls = pkg + ".Ping";
        source(cls, """
                package %s;
                import com.yuanyuan.spi.*;
                import com.yuanyuan.spi.runtime.fixture.PingProvider;
                public class Ping implements PingProvider {
                  public Ping() { %s }
                  public ProviderDescriptor descriptor() { return new ProviderDescriptor("%s", "%s", "1.2", java.util.Set.of()); }
                  public HealthStatus health(CallContext ctx) { return new HealthStatus(HealthStatus.State.UP, "", java.time.Instant.now()); }
                  public String ping(CallContext ctx, String text) {
                    boolean own = Thread.currentThread().getContextClassLoader() == getClass().getClassLoader();
                    return "%s:" + text + (own ? "" : "!tccl"); }
                  public String charge(CallContext ctx, String text) { %s }
                  public PingPort port() { return new PingPort() {
                    public String send(CallContext ctx, String text) { if ("fail".equals(text)) throw SpiException.retryable("503"); return "sent:" + text; }
                    public String query(String id) { return "q:" + id; }
                  }; }
                }
                """.formatted(pkg, constructorBody, providerCode, providerCode, providerCode, chargeBody));
        return service(CapabilityProvider.class.getName(), cls);
    }

    /** 生成包目录 {@code <root>/<目录名>}。 */
    public Path build(String dirName) {
        try {
            Path dir = Files.createDirectories(root.resolve(dirName));
            Path work = Files.createTempDirectory(root, ".build-");
            Path src = Files.createDirectories(work.resolve("src"));
            Path classes = Files.createDirectories(work.resolve("classes"));
            List<String> args = new ArrayList<>(
                    List.of("-d", classes.toString(), "--release", "25", "-proc:none", "-cp", classpath()));
            for (Map.Entry<String, String> s : sources.entrySet()) {
                Path file = src.resolve(s.getKey().replace('.', '/') + ".java");
                Files.createDirectories(file.getParent());
                Files.writeString(file, s.getValue());
                args.add(file.toString());
            }
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler.run(null, null, null, args.toArray(String[]::new)) != 0) {
                throw new IllegalStateException("compile failed for " + code);
            }
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(dir.resolve("plugin.jar")))) {
                try (Stream<Path> files = Files.walk(classes)) {
                    for (Path f : files.filter(Files::isRegularFile).toList()) {
                        put(out, classes.relativize(f).toString().replace('\\', '/'), Files.readAllBytes(f));
                    }
                }
                for (Map.Entry<String, String> r : resources.entrySet()) {
                    put(out, r.getKey(), r.getValue().getBytes(StandardCharsets.UTF_8));
                }
            }
            Files.createDirectories(dir.resolve("lib"));
            Files.writeString(dir.resolve("plugin.properties"), String.join("\n", properties) + "\n");
            Files.writeString(dir.resolve("plugin-manifest.json"), """
                    {"installId": "%s", "version": "%s", "pluginJar": "plugin.jar", "libs": []}
                    """.formatted(code, version));
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void put(JarOutputStream out, String name, byte[] bytes) throws IOException {
        out.putNextEntry(new JarEntry(name));
        ((OutputStream) out).write(bytes);
        out.closeEntry();
    }

    private static String classpath() {
        List<String> entries = new ArrayList<>();
        for (Class<?> c : List.of(
                CapabilityProvider.class,
                PingProvider.class,
                BusinessPlugin.class,
                ApplicationContextAware.class,
                MultiValueMap.class,
                Logger.class,
                Money.class,
                com.yuanyuan.spi.scene.ScenePlugin.class,
                org.springframework.beans.factory.Aware.class)) {
            try {
                entries.add(Path.of(c.getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI())
                        .toString());
            } catch (java.net.URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }
        return String.join(java.io.File.pathSeparator, entries);
    }
}
