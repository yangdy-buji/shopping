package com.yuanyuan;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * AI 读工具只经各模块的 api 包（平台 SPI 计划 N3 验收「工具只经 api」，设计变更 platform-spi #552）。Modulith verify（{@code ModularityTest}）已守住
 * agent 只依赖 allowedDependencies 里各模块的 api 命名接口；这里再对 {@code agent.application.tools} 单独核对：除 agent 自身、公共库与框架外，
 * 只能依赖 {@code com.yuanyuan.<模块>.api} 包，不得触及任何模块的 application / domain / infrastructure，也不直接用 JdbcClient 读别人的表。
 */
class AgentReadToolArchitectureTest {

    static final String TOOLS = "com.yuanyuan.agent.application.tools..";

    final JavaClasses production = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.yuanyuan");

    @Test
    void readToolsDependOnlyOnModuleApis() {
        classes()
                .that()
                .resideInAPackage(TOOLS)
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage(
                        "com.yuanyuan.agent..",
                        "com.yuanyuan.trade.api..",
                        "com.yuanyuan.product.api..",
                        "com.yuanyuan.inventory.api..",
                        "com.yuanyuan.cs.api..",
                        "com.yuanyuan.report.api..",
                        "com.yuanyuan.common..",
                        "com.yuanyuan.spi",
                        "com.yuanyuan.pricing.core..",
                        "java..",
                        "org.springframework.stereotype..",
                        "org.slf4j..")
                .because("读工具只能包装各模块 api 包的查询接口（AI 自动化页「组成 → 读工具」）")
                .check(production);
    }

    @Test
    void readToolsDoNotTouchModuleInternalsOrTables() {
        noClasses()
                .that()
                .resideInAPackage(TOOLS)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "com.yuanyuan.trade.application..",
                        "com.yuanyuan.trade.domain..",
                        "com.yuanyuan.trade.infrastructure..",
                        "com.yuanyuan.cs.application..",
                        "com.yuanyuan.cs.infrastructure..",
                        "com.yuanyuan.product.application..",
                        "com.yuanyuan.product.infrastructure..",
                        "com.yuanyuan.inventory.application..",
                        "com.yuanyuan.inventory.infrastructure..",
                        "com.yuanyuan.report.application..",
                        "com.yuanyuan.report.infrastructure..",
                        "org.springframework.jdbc..")
                .check(production);
    }
}
