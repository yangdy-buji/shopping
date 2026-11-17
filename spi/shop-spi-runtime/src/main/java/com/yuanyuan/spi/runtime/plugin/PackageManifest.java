package com.yuanyuan.spi.runtime.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 包的清单 {@code plugin.properties} 里运行时要用的字段（bmf 的 {@code PluginProperties.load} 不对外，这里自己读）：
 * 是否关键（{@code plugin.critical}）、类型（{@code plugin.type}）、依赖的契约版本范围（{@code plugin.spiRequires}，分号分隔）。
 * 在安装之前从源目录或 zip 里读，安装失败时也知道它是不是关键包。
 */
public record PackageManifest(String code, boolean critical, String type, List<String> spiRequires) {

    static final String FILE = "plugin.properties";
    static final String MANIFEST = "plugin-manifest.json";
    private static final Pattern INSTALL_ID = Pattern.compile("\"installId\"\\s*:\\s*\"([^\"]*)\"");

    public static PackageManifest empty() {
        return new PackageManifest(null, false, null, List.of());
    }

    /** 读包目录（或其下唯一含清单的子目录）或 zip 里的 {@code plugin.properties}；没有时为 {@link #empty()}。 */
    public static PackageManifest read(Path source) {
        try {
            if (Files.isDirectory(source)) {
                Path dir = packageDirectory(source);
                Path file = dir.resolve(FILE);
                Path manifest = dir.resolve(MANIFEST);
                String code = Files.isRegularFile(manifest) ? installId(Files.readString(manifest)) : null;
                if (!Files.isRegularFile(file)) {
                    return new PackageManifest(code, false, null, List.of());
                }
                try (InputStream in = Files.newInputStream(file)) {
                    return parse(in, code);
                }
            }
            try (ZipFile zip = new ZipFile(source.toFile())) {
                String code = null;
                PackageManifest found = null;
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.equals(FILE) || name.endsWith("/" + FILE)) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            found = parse(in, null);
                        }
                    } else if (name.equals(MANIFEST) || name.endsWith("/" + MANIFEST)) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            code = installId(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                }
                return found == null
                        ? new PackageManifest(code, false, null, List.of())
                        : new PackageManifest(code, found.critical(), found.type(), found.spiRequires());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + FILE + " of " + source.getFileName(), e);
        }
    }

    static String installId(String json) {
        Matcher m = INSTALL_ID.matcher(json);
        return m.find() && !m.group(1).isBlank() ? m.group(1).trim() : null;
    }

    static PackageManifest parse(InputStream in, String code) throws IOException {
        Properties p = new Properties();
        p.load(in);
        String critical = p.getProperty("plugin.critical", "false").trim().toLowerCase(Locale.ROOT);
        String requires = p.getProperty("plugin.spiRequires", "");
        return new PackageManifest(
                code,
                "true".equals(critical),
                blankToNull(p.getProperty("plugin.type")),
                Arrays.stream(requires.split(";"))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList());
    }

    /** 与插件管理一致：目录本身有清单就是它，否则找其下 3 层内唯一的清单。 */
    static Path packageDirectory(Path root) throws IOException {
        if (Files.isRegularFile(root.resolve(MANIFEST))) {
            return root;
        }
        try (Stream<Path> walk = Files.walk(root, 3)) {
            List<Path> found = walk.filter(p -> p.getFileName().toString().equals(MANIFEST))
                    .toList();
            return found.size() == 1 ? found.getFirst().getParent() : root;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
