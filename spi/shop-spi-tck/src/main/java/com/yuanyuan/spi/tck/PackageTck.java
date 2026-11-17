package com.yuanyuan.spi.tck;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * 包的契约测试基类（SPI 规范页「版本与兼容」：每个包必须继承并通过；平台 SPI 计划 R5，变更 platform-spi #232–#236）。
 *
 * <p>用法：包模块在 {@code src/test/java} 里写一个以 {@code TckTest} 结尾的类继承本类（如 {@code TemplatePackageTckTest}）。
 * plugins/pom.xml 的 profile {@code bmf-plugin-package} 自动以 test 范围加入本模块，并在 package 之后的 {@code plugin-tck}
 * 执行（integration-test 阶段）里只跑 {@code *TckTest}，经系统属性指向 {@code target/plugin/<code>-<版本>/} 读真实清单；
 * 没有 {@code *TckTest} 的包构建失败。普通单测阶段不跑 {@code *TckTest}。
 *
 * <p>实现了某个契约时，覆盖 {@link #contractSpecs()} 交出该契约的 {@link ContractSpec}（各契约的 TCK 子类提供，如
 * {@code PaymentProviderTck}），才能声明能力。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class PackageTck {

    private PackageUnderTest pkg;

    /** 被测的包；缺省按系统属性读构建产物。 */
    protected PackageUnderTest loadPackage() {
        return PackageUnderTest.fromSystemProperties();
    }

    /** 包实现的契约的能力规格；缺省没有（不实现契约、或实现的契约没有可选能力）。 */
    protected List<ContractSpec<?>> contractSpecs() {
        return List.of();
    }

    protected final PackageUnderTest packageUnderTest() {
        return pkg;
    }

    @BeforeAll
    public final void loadPackageUnderTest() {
        pkg = loadPackage();
    }

    @Test
    public void manifestDeclaresCodeVersionTypeAndContractRanges() {
        assertThat(PackageChecks.manifest(pkg)).as("package manifest").isEmpty();
    }

    @Test
    public void registeredServicesExistAndInstantiate() {
        assertThat(PackageChecks.services(pkg))
                .as("META-INF/services registrations")
                .isEmpty();
    }

    @Test
    public void exactlyOneBusinessPluginNamedAfterThePackageCode() {
        assertThat(PackageChecks.businessPlugin(pkg)).as("BusinessPlugin").isEmpty();
    }

    @Test
    public void classesLiveUnderOnePackageRoot() {
        assertThat(PackageChecks.namespace(pkg)).as("package namespace").isEmpty();
    }

    @Test
    public void classesOnlyUseContractsBmfAndThirdPartyLibraries() {
        assertThat(PackageChecks.dependencies(pkg))
                .as("dependencies on platform classes")
                .isEmpty();
    }

    @Test
    public void providerDescriptorsAreValidStableAndUnique() {
        assertThat(PackageChecks.descriptors(pkg)).as("provider descriptors").isEmpty();
    }

    @Test
    public void implementedContractsAreDeclaredWithinTheirVersionRanges() {
        assertThat(PackageChecks.contractVersions(pkg))
                .as("contract version ranges")
                .isEmpty();
    }

    @Test
    public void declaredCapabilitiesMatchProvidedPorts() {
        assertThat(PackageChecks.capabilities(pkg, contractSpecs()))
                .as("capabilities and ports")
                .isEmpty();
    }
}
