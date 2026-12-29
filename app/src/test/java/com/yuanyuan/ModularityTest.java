package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * Spring Modulith 边界校验（工程与交付规范 §2）：循环依赖或访问其他模块内部包即失败。
 * 反例 fixture 证明校验确实能拦住跨模块访问内部包（迭代 0 退出标准）。
 */
class ModularityTest {

    static final ApplicationModules MODULES = ApplicationModules.of(ShopApplication.class);

    static final Set<String> EXPECTED_MODULES = Set.of(
            "config",
            "analytics",
            "agent",
            "supply",
            "selection",
            "growth",
            "b2b",
            "chat",
            "invoice",
            "user",
            "merchant",
            "product",
            "inventory",
            "search",
            "listing",
            "trade",
            "promotion",
            "payment",
            "aftersale",
            "fulfillment",
            "cs",
            "settlement",
            "notification",
            "report",
            "channel-payment",
            "channel-logistics",
            "channel-open",
            "channel-tax",
            "channel-messaging",
            "channel-ai",
            "web-buyer",
            "web-admin",
            "web-seller",
            "web-open",
            "web-hook",
            "web-b2b");

    /** 测试类所在目录也要导入（fixture 在 test-classes 中）。 */
    static final ImportOption INCLUDE_ALL = location -> true;

    @Test
    void verifiesModuleBoundaries() {
        MODULES.verify();
    }

    @Test
    void detectsExactlyTheAnnotatedModules() {
        Set<String> ids = MODULES.stream()
                .map(ApplicationModule::getIdentifier)
                .map(Object::toString)
                .collect(Collectors.toSet());
        assertThat(ids).isEqualTo(EXPECTED_MODULES);
    }

    @Test
    void rejectsAccessToAnotherModulesInternalPackage() {
        ApplicationModules fixture = ApplicationModules.of("fixture.modulith.violation", INCLUDE_ALL);
        assertThatThrownBy(fixture::verify).hasMessageContaining("beta").hasMessageContaining("AlphaSecret");
    }

    @Test
    void allowsAccessThroughNamedInterface() {
        ApplicationModules fixture = ApplicationModules.of("fixture.modulith.legal", INCLUDE_ALL);
        assertThatCode(fixture::verify).doesNotThrowAnyException();
    }

    /** 总纲 §3 调用矩阵用 allowedDependencies 表达：矩阵外的方向即使走对方 api 包也失败。 */
    @Test
    void rejectsDependencyOutsideTheCallMatrix() {
        ApplicationModules fixture = ApplicationModules.of("fixture.modulith.matrix", INCLUDE_ALL);
        assertThatThrownBy(fixture::verify)
                .hasMessageContaining("gamma")
                .hasMessageContaining("BetaApi")
                .hasMessageNotContaining("AlphaApi");
    }

    /** 正例：矩阵内的方向（"alpha :: api"）可以通过，证明 allowedDependencies 的写法确实放行允许的边。 */
    @Test
    void allowsDependencyInsideTheCallMatrix() {
        ApplicationModules fixture = ApplicationModules.of("fixture.modulith.matrixok", INCLUDE_ALL);
        assertThatCode(fixture::verify).doesNotThrowAnyException();
    }

    /**
     * 模块文档（PlantUML，target/spring-modulith-docs）只是 CI 上传的构建产物、不做断言，生成约 70 秒；本地门禁不需要（测试提速，platform-spi #932）。
     * 要生成时 {@code ./mvnw verify -Dshop.modulith.docs=true}（.github/workflows/ci.yml 带上）。
     */
    @Test
    @EnabledIfSystemProperty(named = "shop.modulith.docs", matches = "true")
    void writesModuleDocumentation() {
        new Documenter(MODULES).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml();
    }
}
