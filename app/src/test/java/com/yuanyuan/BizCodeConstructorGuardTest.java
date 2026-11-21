package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 业务身份过渡构造器守护（平台 SPI 计划 A7，变更 platform-spi #60）：
 * <ul>
 *   <li>事件契约库（{@code com.yuanyuan.events..}）与各模块 api 包里带 {@code bizCode} 组件的 record 只声明规范构造器——
 *       A3–A6 保留的“bizCode 传空串”的旧签名构造器已删除，不得加回（缺失字段由紧凑构造器归一为空串，旧 JSON 仍可反序列化）。
 *   <li>全仓库（主代码与测试）不得以字面量空串作为这些 record 构造的最后一个实参（形如 OrderPaid 构造末参写空串字面量）；
 *       主代码也不得以字面量 null 作为末参：主代码传单据上的业务身份（与订单无关的用变量，值可以为空）。测试传一个真实身份；
 *       只有模拟“没有身份”的事件（A3–A6 之前登记的旧事件、与订单无关的提现流水）时传 null（紧凑构造器归一为空串）。
 * </ul>
 */
class BizCodeConstructorGuardTest {

    private static final Pattern API_PACKAGE = Pattern.compile("^com\\.yuanyuan\\.[a-z.]+\\.api(\\..*)?$");

    @Test
    void recordsCarryingBizCodeDeclareOnlyTheCanonicalConstructor() {
        List<Class<?>> records = bizCodeRecords();
        assertThat(records).as("带 bizCode 的事件与 api record").hasSizeGreaterThanOrEqualTo(45);
        List<String> problems = new ArrayList<>();
        for (Class<?> r : records) {
            if (r.getDeclaredConstructors().length != 1) {
                problems.add("%s 声明了 %d 个构造器".formatted(r.getName(), r.getDeclaredConstructors().length));
            }
        }
        assertThat(problems).as("只允许规范构造器").isEmpty();
    }

    /**
     * 平台 SPI A8（变更 platform-spi #68）补 bizCode 的 35 个履约事件纳入本守护：只有规范构造器、不得以空串字面量构造。
     * 与订单无关的 Provider*、CredentialPoolLow 主代码传具名常量 FulfillmentStore.NO_BIZ_CODE。
     */
    @Test
    void remainingFulfillmentEventsFromA8AreGuarded() {
        Set<String> guarded = new TreeSet<>();
        bizCodeRecords().forEach(r -> guarded.add(r.getName()));
        List<String> expected = FulfillmentAftersaleBizCodeIntegrationTest.A8_EVENTS.stream()
                .map(n -> "com.yuanyuan.events.fulfillment." + n)
                .toList();
        assertThat(expected).hasSize(35);
        assertThat(guarded).containsAll(expected);
    }

    /**
     * 平台 SPI A9（变更 platform-spi #70–#74）补 bizCode 的 41 个事件与 4 个 api 命令纳入本守护：只有规范构造器、不得以空串字面量构造。
     * 与订单无关、或发布时没有单据身份的事件主代码传具名常量 {@code BizCoded.NONE}。
     */
    @Test
    void remainingEventsAndCommandsFromA9AreGuarded() {
        Set<String> guarded = new TreeSet<>();
        bizCodeRecords().forEach(r -> guarded.add(r.getName()));
        List<String> expected = new ArrayList<>(FulfillmentAftersaleBizCodeIntegrationTest.A9_EVENTS.stream()
                .map(n -> "com.yuanyuan.events." + n)
                .toList());
        assertThat(expected).hasSize(41);
        expected.addAll(List.of(
                "com.yuanyuan.inventory.api.StockApi$RestoreCommand",
                "com.yuanyuan.inventory.api.StockApi$ReallocateCommand",
                "com.yuanyuan.promotion.api.PromotionCalcApi$RefundNotice",
                "com.yuanyuan.fulfillment.api.FulfillmentApi$TrackReturnCommand"));
        assertThat(guarded).containsAll(expected);
    }

    @Test
    void noConstructionPassesAnEmptyBizCodeLiteral() throws IOException {
        Set<String> names = new TreeSet<>();
        bizCodeRecords().forEach(r -> names.add(r.getSimpleName()));
        Pattern call = Pattern.compile("\\bnew\\s+(?:[\\w.]+\\.)?(" + String.join("|", names) + ")\\s*\\(");
        Path root = repoRoot();
        List<String> problems = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p :
                    files.filter(BizCodeConstructorGuardTest::isJavaSource).toList()) {
                String src = Files.readString(p, StandardCharsets.UTF_8);
                Matcher m = call.matcher(src);
                while (m.find()) {
                    scanned++;
                    List<String> args = arguments(src, m.end() - 1);
                    String last = args.isEmpty() ? "" : args.get(args.size() - 1);
                    boolean main = p.toString().contains("/src/main/");
                    if (last.equals("\"\"") || (main && last.equals("null"))) {
                        int line = (int) src.substring(0, m.start())
                                        .chars()
                                        .filter(c -> c == '\n')
                                        .count()
                                + 1;
                        problems.add("%s:%d new %s(..., %s)".formatted(root.relativize(p), line, m.group(1), last));
                    }
                }
            }
        }
        assertThat(scanned).as("扫描到的构造调用").isGreaterThan(100);
        assertThat(problems).as("传空串 bizCode 的构造").isEmpty();
    }

    /** 事件契约库与各模块 api 包中带 bizCode 组件的 record。 */
    static List<Class<?>> bizCodeRecords() {
        List<Class<?>> out = new ArrayList<>();
        for (JavaClass c : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.yuanyuan")) {
            String pkg = c.getPackageName();
            if (!pkg.startsWith("com.yuanyuan.events")
                    && !API_PACKAGE.matcher(pkg).matches()) {
                continue;
            }
            Class<?> type = c.reflect();
            if (!type.isRecord()) {
                continue;
            }
            RecordComponent[] comps = type.getRecordComponents();
            if (Arrays.stream(comps).anyMatch(rc -> rc.getName().equals("bizCode"))) {
                out.add(type);
            }
        }
        return out;
    }

    private static boolean isJavaSource(Path p) {
        String s = p.toString();
        return s.endsWith(".java")
                && !s.contains("/target/")
                && !s.contains("/node_modules/")
                && !s.contains("/fixture/arch/");
    }

    /** 从左括号起按顶层逗号切分实参（跳过字符串、字符字面量与嵌套括号）。 */
    static List<String> arguments(String src, int open) {
        List<String> args = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        char quote = 0;
        for (int i = open; i < src.length(); i++) {
            char ch = src.charAt(i);
            if (quote != 0) {
                cur.append(ch);
                if (ch == '\\') {
                    cur.append(src.charAt(++i));
                } else if (ch == quote) {
                    quote = 0;
                }
                continue;
            }
            if (ch == '"' || ch == '\'') {
                quote = ch;
                cur.append(ch);
            } else if (ch == '(' || ch == '{' || ch == '[') {
                if (depth++ > 0) {
                    cur.append(ch);
                }
            } else if (ch == ')' || ch == '}' || ch == ']') {
                if (--depth == 0) {
                    break;
                }
                cur.append(ch);
            } else if (ch == ',' && depth == 1) {
                args.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty() || !args.isEmpty()) {
            args.add(tail);
        }
        return args;
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("common-core/pom.xml"))) {
            p = p.getParent();
        }
        assertThat(p).as("仓库根目录").isNotNull();
        return p;
    }
}
