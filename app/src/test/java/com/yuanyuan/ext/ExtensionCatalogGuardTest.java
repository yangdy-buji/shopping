package com.yuanyuan.ext;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.yuanyuan.common.ext.Extension;
import com.yuanyuan.common.ext.ExtensionMatch;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;

/**
 * 全仓扩展实现的守护（专题“模型扩展与打标”§9.5，变更 iteration-5 #500）：表达式能解析、引用的 code 都已预置、同一扩展点上 match + priority 唯一、
 * 实现是 Bean。“引用未注册 code 启动失败”由这里代替：启动时查库会让不开 Flyway 的测试上下文起不来。
 */
class ExtensionCatalogGuardTest {

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.yuanyuan");

    private static List<JavaClass> implementations() {
        List<JavaClass> out = new ArrayList<>();
        for (JavaClass c : PRODUCTION) {
            // common 的测试 jar 在 classpath 上，里面是执行器自身的测试实现
            if (!c.isInterface()
                    && c.isAssignableTo(ExtensionPoint.class)
                    && !c.getPackageName().startsWith("com.yuanyuan.common")) {
                out.add(c);
            }
        }
        return out;
    }

    private static Set<String> seededCodes() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(root.resolve("db/migration"))) {
            root = root.getParent();
        }
        Set<String> codes = new HashSet<>();
        Pattern p = Pattern.compile("\\('(plat\\.[a-z_]+)', 'PLATFORM'");
        try (var files = Files.list(root.resolve("db/migration"))) {
            for (Path f : files.toList()) {
                Matcher m = p.matcher(Files.readString(f));
                while (m.find()) {
                    codes.add(m.group(1));
                }
            }
        }
        return codes;
    }

    @Test
    void everyImplementationHasAValidUniqueMatchAndIsABean() {
        Set<String> seen = new HashSet<>();
        List<JavaClass> impls = implementations();
        assertThat(impls).isNotEmpty();
        for (JavaClass c : impls) {
            Extension e = c.getAnnotationOfType(Extension.class);
            ExtensionMatch.parse(e.match());
            assertThat(seen.add(e.point().getName() + "|" + e.match() + "|" + e.priority()))
                    .as("duplicate extension %s", c.getName())
                    .isTrue();
            assertThat(c.isMetaAnnotatedWith(Component.class))
                    .as("%s must be a Spring bean", c.getName())
                    .isTrue();
            assertThat(e.point().isAnnotationPresent(ExtensionPointSpec.class)).isTrue();
        }
    }

    @Test
    void referencedCodesAreSeededDefinitions() throws Exception {
        Set<String> seeded = seededCodes();
        assertThat(seeded).contains("plat.oversize", "plat.final_sale");
        for (JavaClass c : implementations()) {
            Extension e = c.getAnnotationOfType(Extension.class);
            assertThat(seeded)
                    .as("%s references an unregistered code", c.getName())
                    .containsAll(ExtensionMatch.parse(e.match()).referencedCodes());
        }
    }

    @Test
    void standardPointsAreWired() {
        Set<String> points = new HashSet<>();
        for (JavaClass c : PRODUCTION) {
            if (c.isInterface()
                    && c.isAssignableTo(ExtensionPoint.class)
                    && !c.getPackageName().startsWith("com.yuanyuan.common")) {
                points.add(c.getSimpleName());
            }
        }
        assertThat(points)
                .contains(
                        "OfferPublishCheckExt",
                        "ProductDisplayExt",
                        "CartAddCheckExt",
                        "OrderSubmitCheckExt",
                        "OrderCreatedExt",
                        "SplitRule",
                        "PickInstructionExt",
                        "FulfillmentHandler",
                        "AftersalePolicyExt",
                        "TemplateSelectExt");
    }
}
