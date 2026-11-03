package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 提示文案资源守护（提示文案 I18N，设计变更 iteration-4 #236）：
 * <ul>
 *   <li>所有 ErrorCode 枚举值在 i18n/messages.properties 有条目，且英文渲染结果与 defaultMessage 逐字一致（撇号 '' 转义也在这里被验证）</li>
 *   <li>代码里引用的 key（MessageText.of / variant、PriceWarnings.of / keyed、PriceWarning.key）都有条目</li>
 *   <li>每个条目都能被 MessageFormat 解析；语言文件 messages_*.properties 的 key 都在基础文件里、占位符个数一致</li>
 * </ul>
 * 放在 app：只有这里的 classpath 有全部模块的错误码枚举。
 */
class MessageResourceGuardTest {

    private static final String BASE = "/" + DefaultMessages.BASENAME + ".properties";

    @Test
    void everyErrorCodeHasAnEnglishEntryEqualToItsDefaultMessage() throws Exception {
        Properties base = load(BASE);
        List<String> problems = new ArrayList<>();
        int count = 0;
        for (Class<?> type : errorCodeEnums()) {
            for (Object constant : type.getEnumConstants()) {
                ErrorCode code = (ErrorCode) constant;
                count++;
                if (!base.containsKey(code.code())) {
                    problems.add("缺少 %s=%s".formatted(code.code(), escape(code.defaultMessage())));
                    continue;
                }
                String rendered = DefaultMessages.find(code.code(), List.of()).orElseThrow();
                if (!rendered.equals(code.defaultMessage())) {
                    problems.add("%s 不一致：资源渲染为 [%s]，枚举为 [%s]（撇号须写 ''）"
                            .formatted(code.code(), rendered, code.defaultMessage()));
                }
            }
        }
        assertThat(count).as("ErrorCode 枚举值总数").isGreaterThan(250);
        assertThat(problems).as("错误码文案与资源文件").isEmpty();
    }

    @Test
    void keysReferencedInCodeExist() throws Exception {
        Properties base = load(BASE);
        Set<String> keys = referencedKeys();
        // 全局异常处理器的非枚举文案、各警告码的默认文案
        keys.add("COMMON_METHOD_NOT_ALLOWED");
        keys.add("COMMON_INVALID_ARGUMENT.malformed");
        assertThat(keys)
                .as("代码引用的 key")
                .contains(
                        "price.warning.LIMIT_EXCEEDED.perOrder",
                        "price.warning.TAX_ESTIMATED.group",
                        "price.warning.RISK_BLOCKED");
        List<String> missing =
                keys.stream().filter(k -> !base.containsKey(k)).sorted().toList();
        assertThat(missing).as("i18n/messages.properties 缺少的 key").isEmpty();
        // 每个计价警告码至少有一条文案（OfferCheckStep 的变体由运行时判定，不在静态扫描内）
        for (String code : warningCodes()) {
            if (code.equals("SERVICE_NOT_AVAILABLE") || code.equals("SLOT_REQUIRED") || code.equals("SLOT_TAKEN")) {
                continue; // 一期未产生（服务、时段随二期）
            }
            String prefix = PriceWarning.key(code, null);
            assertThat(base.stringPropertyNames().stream()
                            .anyMatch(k -> k.equals(prefix) || k.startsWith(prefix + ".")))
                    .as("警告码 %s 的文案", code)
                    .isTrue();
        }
        assertThat(base).containsKey(PriceWarning.key(PriceWarnings.SHIP_RESTRICTED, PriceWarnings.V_MILITARY));
    }

    @Test
    void entriesParseAndLocaleFilesMatchTheBaseFile() throws Exception {
        Properties base = load(BASE);
        for (String key : base.stringPropertyNames()) {
            assertThat(new MessageFormat(base.getProperty(key)).getFormats().length)
                    .as("占位符 " + key)
                    .isGreaterThanOrEqualTo(0);
        }
        Path dir = repoRoot().resolve("common-core/src/main/resources/i18n");
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().matches("messages_.+\\.properties"))
                    .toList()) {
                Properties locale = new Properties();
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    locale.load(r);
                }
                for (String key : locale.stringPropertyNames()) {
                    assertThat(base).as(f.getFileName() + " 的 key 须在基础文件中").containsKey(key);
                    assertThat(new MessageFormat(locale.getProperty(key)).getFormats().length)
                            .as(f.getFileName() + " 占位符个数 " + key)
                            .isEqualTo(new MessageFormat(base.getProperty(key)).getFormats().length);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 扫描

    static List<Class<?>> errorCodeEnums() throws ClassNotFoundException {
        List<Class<?>> out = new ArrayList<>();
        for (JavaClass c : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.yuanyuan")) {
            if (c.isEnum() && c.isAssignableTo(ErrorCode.class)) {
                out.add(Class.forName(c.getName()));
            }
        }
        return out;
    }

    /** 主代码中以字面量 / 常量写出的 key。 */
    static Set<String> referencedKeys() throws IOException, ReflectiveOperationException {
        Map<String, String> constants = stringConstants(PriceWarnings.class);
        Set<String> keys = new TreeSet<>();
        Pattern messageTextOf = Pattern.compile("MessageText\\.of\\(\\s*\"([^\"]+)\"");
        Pattern variant = Pattern.compile("MessageText\\.variant\\(\\s*\\w+\\.(\\w+)\\s*,\\s*\"([^\"]+)\"");
        Pattern warningKey = Pattern.compile("PriceWarning\\.key\\(\\s*\"(\\w+)\"\\s*,\\s*(?:\"(\\w+)\"|null)\\s*\\)");
        // PriceWarnings.of(PriceWarnings.X, <lineKey>) / of(PriceWarnings.X, <lineKey>, PriceWarnings.V_Y, ...) /
        // keyed(...)
        Pattern warnings = Pattern.compile(
                "PriceWarnings\\.(?:of|variant|keyed)\\(\\s*PriceWarnings\\.(\\w+)\\s*,\\s*([^,()]+(?:\\([^()]*\\))?[^,()]*)\\s*(?:,\\s*([^,;]+))?");
        Pattern variantConstant = Pattern.compile("PriceWarnings\\.(V_\\w+)");
        for (Path f : mainSources()) {
            String src = Files.readString(f).replaceAll("\\s+", " ");
            Matcher m = messageTextOf.matcher(src);
            while (m.find()) {
                keys.add(m.group(1));
            }
            m = variant.matcher(src);
            while (m.find()) {
                keys.add(m.group(1) + "." + m.group(2));
            }
            m = warningKey.matcher(src);
            while (m.find()) {
                keys.add(PriceWarning.key(m.group(1), m.group(2)));
            }
            m = warnings.matcher(src);
            while (m.find()) {
                String code = constants.get(m.group(1));
                if (code == null) {
                    continue;
                }
                // 第三个参数：变体常量（可在三元表达式里出现多个）；没有变体常量时为警告码默认文案
                Matcher v = variantConstant.matcher(m.group(3) == null ? "" : m.group(3));
                boolean any = false;
                while (v.find()) {
                    keys.add(PriceWarning.key(code, constants.get(v.group(1))));
                    any = true;
                }
                if (!any) {
                    keys.add(PriceWarning.key(code, null));
                }
            }
        }
        return keys;
    }

    private static Set<String> warningCodes() throws ReflectiveOperationException {
        Set<String> codes = new TreeSet<>();
        for (Map.Entry<String, String> e : stringConstants(PriceWarnings.class).entrySet()) {
            if (!e.getKey().startsWith("V_")) {
                codes.add(e.getValue());
            }
        }
        return codes;
    }

    private static Map<String, String> stringConstants(Class<?> type) throws ReflectiveOperationException {
        Map<String, String> out = new LinkedHashMap<>();
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())
                    && Modifier.isPublic(f.getModifiers())
                    && f.getType() == String.class) {
                out.put(f.getName(), (String) f.get(null));
            }
        }
        return out;
    }

    private static List<Path> mainSources() throws IOException {
        Path root = repoRoot();
        List<Path> out = new ArrayList<>();
        for (String dir :
                List.of("common-core", "common", "pricing-core", "events", "modules", "channel", "web", "app")) {
            if (!Files.isDirectory(root.resolve(dir))) {
                continue;
            }
            try (Stream<Path> s = Files.walk(root.resolve(dir))) {
                s.filter(p -> p.toString().endsWith(".java"))
                        .filter(p -> root.relativize(p).toString().contains("src/main/java/"))
                        .filter(p -> !root.relativize(p).toString().contains("/target/"))
                        .forEach(out::add);
            }
        }
        return out;
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("common-core/pom.xml"))) {
            p = p.getParent();
        }
        assertThat(p).as("仓库根目录").isNotNull();
        return p;
    }

    private static Properties load(String resource) throws IOException {
        Properties p = new Properties();
        try (InputStream in = MessageResourceGuardTest.class.getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    private static String escape(String s) {
        return s.replace("'", "''");
    }
}
